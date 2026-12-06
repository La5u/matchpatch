package dev.lasu.compatlens.core.analyze;

import dev.lasu.compatlens.core.model.IngredientRef;
import dev.lasu.compatlens.core.model.ItemInfo;
import dev.lasu.compatlens.core.model.RecipeInfo;
import dev.lasu.compatlens.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

import static dev.lasu.compatlens.core.analyze.IngredientCategory.*;

public final class HardcodedVanillaDetector {
    private static final Map<String, IngredientCategory> VANILLA_INGREDIENTS = vanillaIngredients();

    public static List<HardcodedRecipeFinding> detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static List<HardcodedRecipeFinding> detect(RegistrySnapshot snapshot, TagIndex index) {
        var substitutes = findSubstitutes(snapshot, index);
        var findings = new ArrayList<HardcodedRecipeFinding>();
        for (RecipeInfo recipe : snapshot.recipes()) {
            if ("minecraft".equals(recipe.modId()) || recipe.id().startsWith("minecraft:")) {
                continue;
            }
            recipe.ingredients().stream()
                    .filter(ingredient -> "item".equals(ingredient.kind()))
                    .map(IngredientRef::value)
                    .filter(ingredient -> ingredient.startsWith("minecraft:"))
                    .distinct()
                    .forEach(ingredient -> {
                        IngredientCategory category = vanillaCategory(ingredient, index);
                        int alternatives = substitutes.getOrDefault(category, Set.of()).size();
                        if (alternatives > 0) {
                            findings.add(finding(snapshot.tagNamespace(), recipe, ingredient, category, alternatives));
                        }
                    });
        }
        findings.sort(Comparator.comparing(HardcodedRecipeFinding::id));
        return List.copyOf(findings);
    }

    private static Map<IngredientCategory, Set<String>> findSubstitutes(
            RegistrySnapshot snapshot, TagIndex index) {
        var substitutes = new EnumMap<IngredientCategory, Set<String>>(IngredientCategory.class);
        // Item membership can be available even when a bridge omitted that item's metadata.
        for (String id : index.taggedItems()) {
            if (!id.startsWith("minecraft:")) {
                for (IngredientCategory category : values()) {
                    if (category.matchingTag(index.tags(id)) != null) {
                        substitutes.computeIfAbsent(category, key -> new HashSet<>()).add(id);
                    }
                }
            }
        }
        for (ItemInfo item : snapshot.items()) {
            if (!ItemNames.modded(item)) {
                continue;
            }
            var match = IngredientClassifier.classify(item, index.tags(item.id()));
            if (match != null) {
                substitutes.computeIfAbsent(match.category(), key -> new HashSet<>()).add(item.id());
            }
        }
        return substitutes;
    }

    private static IngredientCategory vanillaCategory(String ingredient, TagIndex index) {
        IngredientCategory category = VANILLA_INGREDIENTS.get(ItemNames.path(ingredient));
        if (category != null) {
            return category;
        }
        String path = ItemNames.path(ingredient);
        Set<String> tags = index.tags(ingredient);
        if (path.endsWith("_planks") || tags.contains("minecraft:planks")) {
            return PLANK;
        }
        if (path.endsWith("_log") || path.endsWith("_stem") || path.endsWith("_wood")
                || path.endsWith("_hyphae") || tags.contains("minecraft:logs")) {
            return LOG;
        }
        return null;
    }

    private static HardcodedRecipeFinding finding(String namespace, RecipeInfo recipe,
            String ingredient, IngredientCategory category, int alternatives) {
        return new HardcodedRecipeFinding("hardcoded:" + recipe.id() + ":" + ingredient,
                recipe.id(), recipe.modId(), recipe.type(), recipe.resultItem(), recipe.resultCount(),
                ingredient, category.tag(namespace), category.id(), 0.92,
                "Recipe hardcodes vanilla item " + ingredient + " while " + alternatives + " modded "
                        + (alternatives == 1 ? "item belongs" : "items belong")
                        + " to " + category.id());
    }

    private static Map<String, IngredientCategory> vanillaIngredients() {
        var ingredients = new HashMap<String, IngredientCategory>();
        add(ingredients, RAW_FISH, "cod", "salmon", "tropical_fish", "pufferfish");
        add(ingredients, COOKED_FISH, "cooked_cod", "cooked_salmon");
        add(ingredients, MUSHROOM, "brown_mushroom", "red_mushroom");
        add(ingredients, MILK, "milk_bucket");
        add(ingredients, WHEAT, "wheat");
        add(ingredients, EGG, "egg");
        add(ingredients, SUGAR, "sugar");
        add(ingredients, FRUIT, "apple", "melon_slice");
        add(ingredients, VEGETABLE, "potato", "carrot", "beetroot");
        add(ingredients, BERRY, "sweet_berries", "glow_berries");
        add(ingredients, RAW_MEAT, "beef", "porkchop", "chicken", "rabbit", "mutton");
        return Map.copyOf(ingredients);
    }

    private static void add(Map<String, IngredientCategory> ingredients,
            IngredientCategory category, String... names) {
        for (String name : names) {
            ingredients.put(name, category);
        }
    }
}
