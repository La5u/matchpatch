package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Finds recipes that a set of item-to-tag merges would make identical to a recipe with another result.
 * Mods keep an item out of a tag on purpose when they give it its own recipes: Aether skyroot planks make
 * skyroot tools, Alex's Mobs boils emu eggs. Tagging such an item, or rewriting a recipe to the tag, makes the
 * game pick one of the two recipes at random.
 */
final class TagMergeCollisions {
    private TagMergeCollisions() {}

    /** Returns the IDs of recipes that collide only after every item in {@code merges} is treated as its tag. */
    static Set<String> newClashes(RegistrySnapshot snapshot, TagIndex index, Map<String, String> merges) {
        if (merges.isEmpty()) return Set.of();
        var asTag = new HashMap<String, String>();
        // Existing members of the target tags count as the tag too, so an emu egg matches #eggs.
        for (String tag : new HashSet<>(merges.values())) {
            index.members(tag).forEach(member -> asTag.putIfAbsent(member, tag));
        }
        asTag.putAll(merges);
        var groups = new HashMap<String, List<RecipeInfo>>();
        for (RecipeInfo recipe : snapshot.recipes()) {
            String merged = signature(recipe, asTag);
            if (merged != null) groups.computeIfAbsent(merged, key -> new ArrayList<>()).add(recipe);
        }
        var clashes = new HashSet<String>();
        for (List<RecipeInfo> group : groups.values()) {
            if (group.size() < 2) continue;
            for (RecipeInfo recipe : group) {
                String original = signature(recipe, Map.of());
                if (group.stream().anyMatch(other -> !Objects.equals(other.resultItem(), recipe.resultItem())
                        && !Objects.equals(signature(other, Map.of()), original))) {
                    clashes.add(recipe.id());
                }
            }
        }
        return clashes;
    }

    private static String signature(RecipeInfo recipe, Map<String, String> asTag) {
        if (recipe.ingredients().isEmpty()) return null;
        var inputs = new ArrayList<String>();
        for (IngredientRef ingredient : recipe.ingredients()) {
            String value;
            if ("item".equals(ingredient.kind())) {
                String tag = asTag.get(ingredient.value());
                value = tag != null ? "#" + tag : ingredient.value();
            } else {
                value = "#" + ingredient.value();
            }
            inputs.add(value + "x" + ingredient.count());
        }
        for (var fluid : RecipeFluids.read(recipe)) {
            if (!fluid.output()) inputs.add("fluid:" + fluid.selector() + "x" + fluid.amount());
        }
        if (!recipe.type().endsWith("crafting_shaped")) Collections.sort(inputs);
        return recipe.type() + "|" + String.join(",", inputs);
    }
}
