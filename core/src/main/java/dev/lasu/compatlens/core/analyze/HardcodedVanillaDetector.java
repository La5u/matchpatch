package dev.lasu.compatlens.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.lasu.compatlens.core.model.IngredientRef;
import dev.lasu.compatlens.core.model.ItemInfo;
import dev.lasu.compatlens.core.model.RecipeInfo;
import dev.lasu.compatlens.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static dev.lasu.compatlens.core.analyze.IngredientCategory.*;

public final class HardcodedVanillaDetector {
    private static final Map<String, IngredientCategory> VANILLA_INGREDIENTS = vanillaIngredients();
    private static final Set<String> INPUT_FIELDS = Set.of(
            "ingredient", "ingredients", "input", "inputs", "key", "base", "addition", "template",
            "inputItem", "itemInput", "itemInputs", "recipe", "recipes");
    private static final Pattern FOOD_AS_MATERIAL = ItemNames.tokens(
            "troph(?:y|ies)|wallpapers?|terrariums?|lamps?|runes?|dyes?|crates?|bales?|bags?|sacks?|wreaths?|shutters?|tiles");
    private static final Pattern SPECIES_PROCESSING = ItemNames.tokens("mincer|cutting|chopping_board");
    private static final Pattern BACKPACK_RECIPE = ItemNames.tokens("backpack");
    private static final Pattern MILK_BOTTLING = ItemNames.tokens("milk_(?:bottle|jar)|(?:bottle|jar)_of_milk");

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
            List<String> vanillaItems = recipe.ingredients().stream()
                    .filter(ingredient -> "item".equals(ingredient.kind()))
                    .map(IngredientRef::value)
                    .filter(ingredient -> ingredient.startsWith("minecraft:"))
                    .distinct()
                    .toList();
            List<JsonElement> slots = vanillaItems.isEmpty() ? List.of() : inputSlots(recipe.rawJson());
            for (String ingredient : vanillaItems) {
                IngredientCategory category = vanillaCategory(ingredient, index);
                if (category == null) {
                    continue;
                }
                Set<String> alternatives = substitutes.getOrDefault(category, Set.of());
                if (!alternatives.isEmpty()
                        && !preservesIngredientIdentity(recipe, ingredient, category)
                        && !alreadyAcceptsAlternatives(slots, ingredient, category.tag(snapshot.tagNamespace()),
                                alternatives, index)) {
                    findings.add(finding(snapshot.tagNamespace(), recipe, ingredient, category, alternatives.size()));
                }
            }
        }
        findings.sort(Comparator.comparing(HardcodedRecipeFinding::id));
        return List.copyOf(findings);
    }

    private static boolean preservesIngredientIdentity(RecipeInfo recipe, String ingredient,
            IngredientCategory category) {
        String source = ItemNames.path(ingredient);
        String result = recipe.resultItem() == null ? "" : ItemNames.path(recipe.resultItem());
        String recipeName = ItemNames.basename(recipe.id());
        if (category == PLANK || category == LOG) {
            String family = category == PLANK ? WoodMaterial.plankFamily(source) : WoodMaterial.logFamily(source);
            return family != null && (containsName(result, family) || containsName(recipeName, family)
                    || recipe.ingredients().stream().map(IngredientRef::value)
                            .anyMatch(other -> other.startsWith("minecraft:") && !ingredient.equals(other)
                                    && containsName(ItemNames.path(other), family)));
        }
        String type = recipe.type() == null ? "" : ItemNames.path(recipe.type());
        if (FOOD_AS_MATERIAL.matcher(result).find() || FOOD_AS_MATERIAL.matcher(recipeName).find()
                || BACKPACK_RECIPE.matcher(type).find()) {
            return true;
        }
        boolean singleIngredient = recipe.ingredients().size() == 1;
        if (singleIngredient && (type.equals("haunting")
                || ((category == RAW_MEAT || category == RAW_FISH || category == COOKED_FISH)
                        && SPECIES_PROCESSING.matcher(type).find()))) {
            return true;
        }
        if (category == BERRY && source.equals("glow_berries")
                && (containsName(result, "glow") || containsName(result, "glowing"))) {
            return true;
        }
        if (category == MILK) {
            return MILK_BOTTLING.matcher(result).find();
        }
        if (category == WHEAT || category == SUGAR || category == EGG) {
            return false;
        }
        String singular = source.endsWith("_berries")
                ? source.substring(0, source.length() - "berries".length()) + "berry" : source;
        return containsName(result, source) || containsName(result, singular)
                || (singleIngredient && (containsName(recipeName, source) || containsName(recipeName, singular)));
    }

    private static boolean containsName(String name, String token) {
        return ("_" + name.replace('/', '_') + "_").contains("_" + token + "_");
    }

    private static List<JsonElement> inputSlots(String rawJson) {
        if (rawJson == null) {
            return List.of();
        }
        try {
            var slots = new ArrayList<JsonElement>();
            collectSlots(JsonParser.parseString(rawJson), slots);
            return slots;
        } catch (JsonParseException ignored) {
            return List.of();
        }
    }

    private static void collectSlots(JsonElement recipe, List<JsonElement> slots) {
        if (!recipe.isJsonObject()) {
            return;
        }
        for (var entry : recipe.getAsJsonObject().entrySet()) {
            String field = entry.getKey();
            JsonElement value = entry.getValue();
            if (!INPUT_FIELDS.contains(field)) {
                continue;
            }
            switch (field) {
                case "key" -> {
                    if (value.isJsonObject()) {
                        slots.addAll(value.getAsJsonObject().asMap().values());
                    }
                }
                case "recipes" -> {
                    if (value.isJsonArray()) {
                        value.getAsJsonArray().forEach(branch -> collectSlots(branch, slots));
                    }
                }
                case "recipe" -> collectSlots(value, slots);
                case "ingredients", "inputs" -> {
                    if (value.isJsonArray()) {
                        value.getAsJsonArray().forEach(slots::add);
                    }
                }
                default -> slots.add(value);
            }
        }
    }

    private static boolean alreadyAcceptsAlternatives(List<JsonElement> slots, String ingredient,
            String suggestedTag, Set<String> alternatives, TagIndex index) {
        boolean found = false;
        for (JsonElement slot : slots) {
            if (!containsItem(slot, ingredient)) {
                continue;
            }
            found = true;
            if (!slot.isJsonArray() || slot.getAsJsonArray().asList().stream().noneMatch(option -> {
                String item = selector(option, "item");
                String tag = selector(option, "tag");
                return (item != null && alternatives.contains(item))
                        || (tag != null && (tag.equals(suggestedTag)
                                || alternatives.stream().anyMatch(id -> index.tags(id).contains(tag))));
            })) {
                return false;
            }
        }
        return found;
    }

    private static boolean containsItem(JsonElement slot, String ingredient) {
        if (slot.isJsonArray()) {
            return slot.getAsJsonArray().asList().stream().anyMatch(option -> containsItem(option, ingredient));
        }
        return ingredient.equals(selector(slot, "item"));
    }

    private static String selector(JsonElement slot, String key) {
        if (!slot.isJsonObject()) {
            return null;
        }
        JsonElement value = slot.getAsJsonObject().get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            return null;
        }
        String id = value.getAsString();
        return id.contains(":") ? id : "minecraft:" + id;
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
            var match = IngredientClassifier.classify(item, index.tags(item.id()), index.itemIds());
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
        if (PLANK.matchingTag(tags) != null || WoodMaterial.plankFamily(path) != null) {
            return PLANK;
        }
        if (LOG.matchingTag(tags) != null
                || (WoodMaterial.logFamily(path) != null && !path.equals("mushroom_stem"))) {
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
