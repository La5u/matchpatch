package dev.lasu.matchpatch.core.server;

import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.analyze.RecipeConditions;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.UiSyncPayload;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public record ApplyVerification(Count tagAdditions, Count recipeRemovals, Count recipeRewrites,
                                Count conversions, List<String> unconfirmed, List<String> failures) {
    public record Count(int requested, int confirmed) {}

    static ApplyVerification verify(RegistrySnapshot snapshot, PatchPlan plan) {
        var recipes = new HashMap<String, RecipeInfo>();
        snapshot.recipes().forEach(recipe -> recipes.put(recipe.id(), recipe));
        var skipped = new HashSet<>(snapshot.skippedRecipes());
        var tags = new HashMap<String, Set<String>>();
        snapshot.tags().forEach((tag, members) -> tags.put(tag, new HashSet<>(members)));
        var issues = new ArrayList<String>();
        var failures = new ArrayList<String>();

        Set<PatchPlan.TagAddition> additions = new LinkedHashSet<>();
        for (var addition : plan.tagAdditions()) {
            addition.items().forEach(item -> additions.add(new PatchPlan.TagAddition(canonicalId(tagId(addition.tag())), List.of(item))));
        }
        int confirmedTags = 0;
        for (var addition : additions) {
            String item = addition.items().get(0);
            Set<String> members = tags.getOrDefault(addition.tag(), Set.of());
            Set<String> expected = item.startsWith("#") ? tags.getOrDefault(canonicalId(tagId(item)), Set.of()) : Set.of(canonicalId(item));
            if (!expected.isEmpty() && members.containsAll(expected)) {
                confirmedTags++;
            } else {
                failures.add("Tag #" + addition.tag() + " did not gain " + item);
            }
        }

        Set<String> removals = new LinkedHashSet<>(plan.recipeRemovals());
        int confirmedRemovals = 0;
        for (String id : removals) {
            if (!recipes.containsKey(id) && !skipped.contains(id) && !skipped.contains("<unknown>")) {
                confirmedRemovals++;
            } else if (recipes.containsKey(id)) {
                failures.add("Recipe " + id + " is still loaded");
            } else {
                issues.add("Could not confirm removal of recipe " + id);
            }
        }

        var rewrites = plan.recipeRewrites().stream().distinct()
                .filter(rewrite -> !removals.contains(rewrite.recipeId())).toList();
        var conditions = new RecipeConditions(snapshot);
        int confirmedRewrites = 0;
        for (var rewrite : rewrites) {
            RecipeInfo live = recipes.get(rewrite.recipeId());
            boolean countMatches = live != null && (rewrite.outputCountOverride() == null
                    || rewrite.outputCountOverride() == live.resultCount());
            if (countMatches && supersededBySlot(rewrite, rewrites)
                    && (!hasSelector(live, rewrite.fromItem()) || hasSelector(live, rewrite.replacement()))) {
                confirmedRewrites++;
                continue;
            }
            if (countMatches && live.rewritable() && confirmsInput(live, rewrite, conditions)) {
                confirmedRewrites++;
            } else {
                String subject = rewrite.slotIndex() != null ? "slot " + (rewrite.slotIndex() + 1)
                        : rewrite.hasInput() ? rewrite.fromItem() : "output count";
                String issue = "Could not confirm rewrite of " + subject + " in recipe " + rewrite.recipeId();
                if (live == null && (skipped.contains(rewrite.recipeId()) || skipped.contains("<unknown>"))) {
                    issues.add(issue);
                } else {
                    failures.add(issue);
                }
            }
        }

        int confirmedConversions = 0;
        for (var conversion : plan.customConversions()) {
            RecipeInfo recipe = recipes.get(conversion.id());
            if (recipe != null && "minecraft:crafting_shapeless".equals(recipe.type())
                    && conversion.outputItem().equals(recipe.resultItem())
                    && conversion.outputCount() == recipe.resultCount()
                    && hasIngredient(recipe, "item", conversion.inputItem())) {
                confirmedConversions++;
            } else {
                String issue = "Could not confirm conversion " + conversion.id();
                if (recipe == null && (skipped.contains(conversion.id()) || skipped.contains("<unknown>"))) {
                    issues.add(issue);
                } else {
                    failures.add(issue);
                }
            }
        }
        issues.addAll(failures);
        return new ApplyVerification(new Count(additions.size(), confirmedTags), new Count(removals.size(), confirmedRemovals),
                new Count(rewrites.size(), confirmedRewrites), new Count(plan.customConversions().size(), confirmedConversions),
                List.copyOf(issues), List.copyOf(failures));
    }

    /** A slot override on the same item takes over from a recipe-wide swap, so the tag may legitimately be absent. */
    private static boolean supersededBySlot(PatchPlan.RecipeRewrite rewrite, List<PatchPlan.RecipeRewrite> rewrites) {
        if (rewrite.slotIndex() != null || !rewrite.hasInput()) return false;
        return rewrites.stream().anyMatch(other -> other.slotIndex() != null
                && other.recipeId().equals(rewrite.recipeId()) && rewrite.fromItem().equals(other.fromItem()));
    }

    private static boolean confirmsInput(RecipeInfo recipe, PatchPlan.RecipeRewrite rewrite, RecipeConditions conditions) {
        if (!rewrite.hasInput()) return true;
        String target = rewrite.replacement();
        if (!hasSelector(recipe, target)) return false;
        if (rewrite.slotIndex() == null) {
            return target.equals(rewrite.fromItem()) || !hasSelector(recipe, rewrite.fromItem());
        }
        var grid = UiSyncPayload.recipeGrid(recipe, null, conditions);
        if (!grid.shaped() && (rewrite.fromItem() == null || rewrite.fromItem().isBlank())) {
            // A shapeless recipe packs new ingredients into the end of its ingredient list.
            return true;
        }
        String canonical = (target.startsWith("#") ? "#" : "") + canonicalId(tagId(target));
        return grid.slots3x3().get(rewrite.slotIndex()).contains(canonical);
    }

    private static boolean hasSelector(RecipeInfo recipe, String selector) {
        String id = tagId(selector);
        return hasIngredient(recipe, selector.startsWith("#") ? "tag" : "item", canonicalId(id));
    }

    private static boolean hasIngredient(RecipeInfo recipe, String kind, String id) {
        return recipe.ingredients().stream().anyMatch(ingredient -> kind.equals(ingredient.kind()) && id.equals(ingredient.value()));
    }

    private static String canonicalId(String value) {
        return value.contains(":") ? value : "minecraft:" + value;
    }

    private static String tagId(String value) {
        return value.startsWith("#") ? value.substring(1) : value;
    }
}
