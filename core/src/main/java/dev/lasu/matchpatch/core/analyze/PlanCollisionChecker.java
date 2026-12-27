package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.model.MinecraftVersion;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class PlanCollisionChecker {
    private PlanCollisionChecker() {}

    public static List<RecipeCollisionFinding> check(RegistrySnapshot snapshot, PatchPlan plan) {
        return check(snapshot, plan, RecipeCollisionDetector.detect(snapshot));
    }

    public static List<RecipeCollisionFinding> check(RegistrySnapshot snapshot, PatchPlan plan,
                                                      List<RecipeCollisionFinding> baseline) {
        if (plan.tagAdditions().isEmpty() && plan.recipeRewrites().isEmpty() && plan.customConversions().isEmpty()) {
            return List.of();
        }

        Map<String, List<String>> tags = new LinkedHashMap<>(snapshot.tags());
        var changes = DatapackExporter.tagChanges(snapshot, plan);
        Set<String> knownItems = new TagIndex(snapshot).itemIds();
        changes.values().forEach((tag, values) -> {
            String id = tagId(tag);
            var members = new ArrayList<>(changes.repairs().contains(tag)
                    ? List.<String>of() : tags.getOrDefault(id, List.of()));
            for (String value : values) {
                if (value.startsWith("#")) {
                    members.add("#" + tagId(value));
                } else {
                    String item = RecipeConditions.resourceId(value);
                    if (knownItems.isEmpty() || knownItems.contains(item)) members.add(item);
                }
            }
            tags.put(id, members);
        });

        var rewritten = DatapackExporter.rewrittenRecipes(snapshot, plan);
        Set<String> removals = Set.copyOf(plan.recipeRemovals());
        var recipes = new LinkedHashMap<String, RecipeInfo>();
        for (RecipeInfo recipe : snapshot.recipes()) {
            if (removals.contains(recipe.id())) {
                continue;
            }
            var json = rewritten.get(recipe.id());
            recipes.put(recipe.id(), json == null ? recipe : new RecipeInfo(recipe.id(), recipe.modId(), recipe.type(),
                    recipe.resultItem(), recipe.resultCount(), recipe.ingredients(), json.toString()));
        }

        var version = MinecraftVersion.of(snapshot.mcVersion());
        var conversionIds = new HashSet<String>();
        for (var conversion : plan.customConversions()) {
            String id = RecipeConditions.resourceId(conversion.id());
            if (id == null) {
                throw new IllegalArgumentException("Missing resource ID");
            }
            if (rewritten.containsKey(id) || removals.contains(id) || !conversionIds.add(id)) {
                throw new IllegalArgumentException("Multiple recipes target " + id);
            }
            var json = DatapackExporter.conversionRecipe(conversion, version);
            String modId = id.substring(0, id.indexOf(':'));
            recipes.put(id, new RecipeInfo(id, modId, json.get("type").getAsString(),
                    conversion.outputItem(), conversion.outputCount(), List.of(), json.toString()));
        }

        var virtual = new RegistrySnapshot(snapshot.mcVersion(), snapshot.loader(), snapshot.tagNamespace(),
                snapshot.generatedAt(), snapshot.mods(), snapshot.items(), tags, List.copyOf(recipes.values()),
                snapshot.skippedRecipes(), snapshot.warnings(), snapshot.brokenTags(), snapshot.nestedTags(), snapshot.fluids());
        // A different witness for the same recipe pair is still a pre-existing collision.
        var existing = baseline.stream().map(RecipeCollisionFinding::id).collect(Collectors.toSet());
        return RecipeCollisionDetector.detect(virtual).stream()
                .filter(finding -> !existing.contains(finding.id())).toList();
    }

    private static String tagId(String value) {
        if (value == null || value.isBlank() || "#".equals(value)) {
            throw new IllegalArgumentException("Missing tag ID");
        }
        return RecipeConditions.resourceId(value.startsWith("#") ? value.substring(1) : value);
    }
}
