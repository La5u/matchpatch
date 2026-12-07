package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.util.ArrayList;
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
        if (plan.tagAdditions().isEmpty() && plan.recipeRewrites().isEmpty()) {
            return List.of();
        }

        Map<String, List<String>> tags = new LinkedHashMap<>(snapshot.tags());
        for (var addition : plan.tagAdditions()) {
            String tag = tagId(addition.tag());
            var members = new ArrayList<>(tags.getOrDefault(tag, List.of()));
            for (String item : addition.items()) {
                members.add(item.startsWith("#") ? "#" + tagId(item) : RecipeConditions.resourceId(item));
            }
            tags.put(tag, members);
        }

        var rewritten = DatapackExporter.rewrittenRecipes(snapshot, plan);
        Set<String> removals = Set.copyOf(plan.recipeRemovals());
        var recipes = new ArrayList<RecipeInfo>();
        for (RecipeInfo recipe : snapshot.recipes()) {
            if (removals.contains(recipe.id())) {
                continue;
            }
            var json = rewritten.get(recipe.id());
            recipes.add(json == null ? recipe : new RecipeInfo(recipe.id(), recipe.modId(), recipe.type(),
                    recipe.resultItem(), recipe.resultCount(), recipe.ingredients(), json.toString()));
        }

        var virtual = new RegistrySnapshot(snapshot.mcVersion(), snapshot.loader(), snapshot.tagNamespace(),
                snapshot.generatedAt(), snapshot.mods(), snapshot.items(), tags, recipes);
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
