package dev.lasu.matchpatch.core.server;

import dev.lasu.matchpatch.core.analyze.RecipeConditions;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeJsonIngredients;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.UiSyncPayload;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public record ApplyVerification(Count tagAdditions, Count recipeRemovals, Count recipeRewrites,
                                Count conversions, List<String> unconfirmed, List<String> failures) {
    public record Count(int requested, int confirmed) {}

    private static final String SHAPELESS = "minecraft:crafting_shapeless";

    static ApplyVerification verify(RegistrySnapshot snapshot, PatchPlan plan) {
        return verify(snapshot, plan, Map.of(), "datapack");
    }

    static ApplyVerification verify(RegistrySnapshot snapshot, PatchPlan plan, Map<String, RecipeInfo> originals,
                                    String format) {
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
        var exactInputs = checkIngredientLists(snapshot, originals, recipes, rewrites, conditions, format);
        int confirmedRewrites = 0;
        for (var rewrite : rewrites) {
            RecipeInfo live = recipes.get(rewrite.recipeId());
            if (rewrite.fluid() != null) {
                var fluid = rewrite.fluid();
                RecipeInfo before = originals.get(rewrite.recipeId());
                if (live != null && (before == null || before.type().equals(live.type()))
                        && snapshot.fluids().contains(fluid.to())
                        && conditions.fluids(live).stream().anyMatch(stack -> stack.editable()
                            && stack.slot() == fluid.slot() && stack.output() == fluid.output()
                            && stack.selector().equals(fluid.to()) && stack.amount() == fluid.amount())) {
                    confirmedRewrites++;
                } else {
                    failures.add("Could not confirm " + fluid.label() + " in " + rewrite.recipeId() + " after reload");
                }
                continue;
            }
            boolean countMatches = live != null && (rewrite.outputCountOverride() == null
                    || rewrite.outputCountOverride() == live.resultCount());
            Boolean exact = exactInputs.get(rewrite.recipeId());
            if (countMatches && (exact != null ? exact : confirmsRewrite(live, rewrite, rewrites, conditions))) {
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
            if (recipe != null && SHAPELESS.equals(recipe.type())
                    && conversion.outputItem().equals(recipe.resultItem())
                    && conversion.outputCount() == recipe.resultCount()
                    && recipe.ingredients().equals(List.of(new IngredientRef("item", canonicalId(conversion.inputItem()), 1)))) {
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

    /**
     * Rebuild the intended ingredients from this revision's originals, including on undo and no-op checks.
     * A blank preview slot appends an ingredient. Its screen index cannot identify it after reload.
     */
    private static Map<String, Boolean> checkIngredientLists(
            RegistrySnapshot snapshot, Map<String, RecipeInfo> originals, Map<String, RecipeInfo> live,
            List<PatchPlan.RecipeRewrite> rewrites, RecipeConditions conditions, String format) {
        var check = new HashSet<String>();
        var jsonEdits = new HashSet<String>();
        var outputEdits = new HashSet<String>();
        for (var edit : rewrites) {
            String id = edit.recipeId();
            RecipeInfo original = originals.get(id);
            if (original == null) continue;
            if (edit.outputCountOverride() != null) outputEdits.add(id);
            if (edit.slotIndex() != null || edit.outputCountOverride() != null) jsonEdits.add(id);
            // Modded recipes can also expose an ingredients array in the slot editor.
            if (SHAPELESS.equals(original.type()) || (edit.slotIndex() != null && blankSource(edit)
                    && !UiSyncPayload.recipeGrid(original, null, conditions).shaped())) {
                check.add(id);
            }
        }
        if (check.isEmpty()) return Map.of();

        var edits = rewrites.stream().filter(edit -> check.contains(edit.recipeId())).toList();
        var source = new RegistrySnapshot(snapshot.mcVersion(), snapshot.loader(), snapshot.tagNamespace(),
                snapshot.generatedAt(), snapshot.mods(), snapshot.items(), snapshot.tags(), List.copyOf(originals.values()),
                snapshot.skippedRecipes(), snapshot.warnings(), snapshot.brokenTags(), snapshot.nestedTags(), snapshot.fluids());
        var plan = new PatchPlan(snapshot.mcVersion(), snapshot.loader(), "", List.of(), edits, List.of());
        var matches = new HashMap<String, Boolean>();
        DatapackExporter.rewrittenRecipes(source, plan).forEach((id, json) -> {
            RecipeInfo original = originals.get(id);
            RecipeInfo actual = live.get(id);
            var active = conditions.editableRecipe(json, original.type());
            if (actual == null || !original.type().equals(actual.type()) || !java.util.Objects.equals(original.resultItem(), actual.resultItem())
                    || (!outputEdits.contains(id) && original.resultCount() != actual.resultCount())
                    || active == null || !active.has("ingredients")) {
                matches.put(id, false);
                return;
            }
            String raw = active.toString();
            var expected = RecipeJsonIngredients.fallback(List.of(), raw);
            boolean same = !expected.isEmpty() && quantities(expected).equals(quantities(actual.ingredients()));
            // Script-only KubeJS replaceInput changes live ingredients but leaves the source resource untouched.
            if (same && (!"kubejs".equals(format) || jsonEdits.contains(id))) {
                var wanted = new RecipeInfo(id, original.modId(), original.type(), original.resultItem(),
                        original.resultCount(), expected, raw);
                same = actual.rewritable() && slots(wanted, conditions).equals(slots(actual, conditions));
            }
            matches.put(id, same);
        });
        return matches;
    }

    /** 1.20 groups duplicate inputs into one count. 1.21 reports them separately. */
    private static Map<String, Long> quantities(List<IngredientRef> ingredients) {
        return ingredients.stream().collect(Collectors.groupingBy(i -> i.kind() + ":" + canonicalId(i.value()),
                Collectors.summingLong(IngredientRef::count)));
    }

    /** Keep alternatives together so [A or B] cannot be mistaken for [A] plus [B]. */
    private static Map<Set<String>, Long> slots(RecipeInfo recipe, RecipeConditions conditions) {
        return UiSyncPayload.recipeGrid(recipe, null, conditions).slots3x3().stream()
                .filter(slot -> !slot.isEmpty()).collect(Collectors.groupingBy(Set::copyOf, Collectors.counting()));
    }

    private static boolean confirmsRewrite(RecipeInfo live, PatchPlan.RecipeRewrite rewrite,
                                           List<PatchPlan.RecipeRewrite> rewrites, RecipeConditions conditions) {
        return (supersededBySlot(rewrite, rewrites)
                && (!hasSelector(live, rewrite.fromItem()) || hasSelector(live, rewrite.replacement())))
                || (live.rewritable() && confirmsInput(live, rewrite, conditions));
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
        if (!grid.shaped() && blankSource(rewrite)) {
            // Without the original recipe, presence alone cannot prove that a new slot was added.
            return false;
        }
        String canonical = (target.startsWith("#") ? "#" : "") + canonicalId(tagId(target));
        return grid.slots3x3().get(rewrite.slotIndex()).contains(canonical);
    }

    private static boolean blankSource(PatchPlan.RecipeRewrite rewrite) {
        return rewrite.fromItem() == null || rewrite.fromItem().isBlank();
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
