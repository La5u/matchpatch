package dev.lasu.matchpatch.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static dev.lasu.matchpatch.core.analyze.IngredientCategory.*;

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
    private static final Pattern TURDUCKEN = ItemNames.tokens("turducken");
    private static final Pattern WOOL_NAME = Pattern.compile(
            "(?:white|orange|magenta|light_blue|yellow|lime|pink|gray|light_gray|cyan|purple|blue|brown|green|red|black)_wool");

    public static List<HardcodedRecipeFinding> detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static List<HardcodedRecipeFinding> detect(RegistrySnapshot snapshot, TagIndex index) {
        return detect(snapshot, index, DuplicateNameDetector.detect(snapshot, index, true));
    }

    static List<HardcodedRecipeFinding> detect(RegistrySnapshot snapshot, TagIndex index, List<DuplicateGroup> groups) {
        var duplicateByItem = new HashMap<String, DuplicateGroup>();
        groups.forEach(group -> group.items().forEach(item -> duplicateByItem.put(item.id(), group)));
        var metadata = new HashMap<String, ItemInfo>();
        snapshot.items().forEach(item -> metadata.put(item.id(), item));
        var substitutes = findSubstitutes(snapshot, index, metadata);
        var unsafeTags = unsafeMaterialTags(snapshot.tagNamespace(), index, metadata);
        var stoneUtilityMembers = new HashMap<String, Set<String>>();
        for (String id : index.taggedItems()) {
            if (!id.startsWith("minecraft:")) {
                for (String tag : List.of("minecraft:stone_crafting_materials", "minecraft:stone_tool_materials")) {
                    if (index.tags(id).contains(tag)) {
                        stoneUtilityMembers.computeIfAbsent(tag, key -> new HashSet<>()).add(id);
                    }
                }
            }
        }
        var findings = new ArrayList<HardcodedRecipeFinding>();
        var conditions = new RecipeConditions(snapshot, index);
        for (RecipeInfo original : snapshot.recipes()) {
            RecipeInfo recipe = auditSource(original, conditions);
            if ("minecraft".equals(recipe.modId()) || recipe.id().startsWith("minecraft:")) {
                continue;
            }
            List<String> reported = recipe.ingredients().stream()
                    .filter(ingredient -> "item".equals(ingredient.kind()))
                    .map(IngredientRef::value)
                    .distinct()
                    .toList();
            // Some recipes report inputs their file never names: Pixelmon infusers list every fuel, Quark's mixed
            // chests compute oak planks in code. Only items the file names can be rewritten, so skip the rest.
            List<String> fixedItems = noSource(recipe.rawJson()) ? reported
                    : reported.stream().filter(item -> inSource(recipe.rawJson(), item)).toList();
            List<JsonElement> slots = fixedItems.isEmpty() ? List.of() : inputSlots(recipe.rawJson());
            // Fabric may reevaluate pack conditions differently on /reload (e.g. Simple Radio).
            // Preserve the finding and source for inspection, but don't promise a stable rewrite.
            boolean conditional = "fabric".equals(snapshot.loader()) && recipe.rawJson() != null
                    && recipe.rawJson().contains("\"fabric:load_conditions\"");
            for (String ingredient : fixedItems) {
                DuplicateGroup group = duplicateByItem.get(ingredient);
                if (group != null) {
                    Set<String> alternatives = group.items().stream().map(DuplicateGroup.Item::id)
                            .filter(id -> !id.equals(ingredient)).collect(Collectors.toSet());
                    if (!alreadyAcceptsAlternatives(slots, ingredient, group.suggestedTag(), alternatives, index)) {
                        findings.add(new HardcodedRecipeFinding("hardcoded:" + recipe.id() + ":" + ingredient,
                                recipe.id(), recipe.modId(), recipe.type(), recipe.resultItem(), recipe.resultCount(),
                                ingredient, group.suggestedTag(), group.normalizedName(), 0.92,
                                "Recipe hardcodes " + ingredient + " from a cross-mod duplicate group"
                                        + conditionNote(conditional),
                                recipe.rewritable() && !conditional, group.id()));
                    }
                    continue;
                }
                if (!ingredient.startsWith("minecraft:")) {
                    continue;
                }
                IngredientCategory category = vanillaCategory(ingredient, index);
                if (category == null) {
                    continue;
                }
                if (preservesIngredientIdentity(recipe, ingredient, category)) {
                    continue;
                }
                String tag = category == MILK ? IngredientClassifier.milkTag(snapshot.tagNamespace(), index)
                        : MaterialForms.tag(category, snapshot.tagNamespace(), ingredient);
                Set<String> alternatives = substitutes.getOrDefault(category, Set.of());
                if (category == LOG && ItemNames.path(ingredient).startsWith("stripped_")) {
                    tag = snapshot.tagNamespace() + ":stripped_logs";
                    Set<String> members = index.members(tag);
                    if (members.stream().anyMatch(id -> !ItemNames.path(id).startsWith("stripped_"))) {
                        continue;
                    }
                    alternatives = alternatives.stream().filter(members::contains).collect(Collectors.toSet());
                } else if (category == DEEPSLATE && MaterialForms.isCobbled(ingredient)) {
                    String utilityTag = MaterialRecipeRules.deepslateUtilityTag(recipe);
                    if (stoneUtilityMembers.containsKey(utilityTag)) {
                        tag = utilityTag;
                        alternatives = stoneUtilityMembers.get(tag);
                    } else {
                        alternatives = alternatives.stream().filter(MaterialForms::isCobbled)
                                .collect(Collectors.toSet());
                        if (!"c".equals(snapshot.tagNamespace())) {
                            tag = utilityTag;
                        }
                    }
                } else if (category == DEEPSLATE) {
                    alternatives = alternatives.stream().filter(id -> !MaterialForms.isCobbled(id))
                            .collect(Collectors.toSet());
                }
                if (!alternatives.isEmpty() && !unsafeTags.contains(tag)
                        && !alreadyAcceptsAlternatives(slots, ingredient, tag,
                                alternatives, index)) {
                    findings.add(finding(tag, recipe, ingredient, category, alternatives.size(), conditional));
                }
            }
        }
        findings.sort(Comparator.comparing(HardcodedRecipeFinding::id));
        return withoutNewCollisions(snapshot, index, findings);
    }

    /**
     * Drops rewrites that would make two different recipes identical. Doggy Talents makes miso from a red mushroom
     * and natto from a brown one; turning both into #mushrooms would leave one of them uncraftable.
     */
    private static List<HardcodedRecipeFinding> withoutNewCollisions(RegistrySnapshot snapshot, TagIndex index,
                                                                     List<HardcodedRecipeFinding> findings) {
        var merges = new HashMap<String, String>();
        findings.forEach(finding -> merges.put(finding.hardcodedItem(), finding.suggestedTag()));
        Set<String> clashes = TagMergeCollisions.newClashes(snapshot, index, merges);
        return findings.stream().filter(finding -> !clashes.contains(finding.recipeId())).toList();
    }

    private static RecipeInfo auditSource(RecipeInfo recipe, RecipeConditions conditions) {
        String source = recipe.rawJson();
        if (source == null || !source.contains("forge:conditional")) return recipe;
        try {
            var json = JsonParser.parseString(source).getAsJsonObject();
            var active = conditions.editableRecipe(json, recipe.type());
            if (active == json) return recipe;
            return new RecipeInfo(recipe.id(), recipe.modId(), recipe.type(), recipe.resultItem(), recipe.resultCount(),
                    recipe.ingredients(), active == null ? null : active.toString());
        } catch (RuntimeException ignored) {
            return recipe;
        }
    }

    private static boolean preservesIngredientIdentity(RecipeInfo recipe, String ingredient,
            IngredientCategory category) {
        String source = ItemNames.path(ingredient);
        String result = recipe.resultItem() == null ? "" : ItemNames.path(recipe.resultItem());
        String recipeName = ItemNames.basename(recipe.id());
        if (MaterialForms.includes(category)) {
            return (category == MELON_SLICE && FOOD_AS_MATERIAL.matcher(result).find())
                    || MaterialRecipeRules.preservesIdentity(recipe, ingredient, category);
        }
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
        if (category == RAW_MEAT && TURDUCKEN.matcher(result).find()) {
            return true;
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
        JsonElement value = slot.isJsonObject() ? slot.getAsJsonObject().get(key) : slot;
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            return null;
        }
        String id = value.getAsString();
        if (!slot.isJsonObject()) {
            boolean tag = id.startsWith("#");
            if (tag != key.equals("tag")) {
                return null;
            }
            if (tag) {
                id = id.substring(1);
            }
        }
        return id.contains(":") ? id : "minecraft:" + id;
    }

    private static Map<IngredientCategory, Set<String>> findSubstitutes(
            RegistrySnapshot snapshot, TagIndex index, Map<String, ItemInfo> metadata) {
        var substitutes = new EnumMap<IngredientCategory, Set<String>>(IngredientCategory.class);
        // Item membership can be available even when a bridge omitted that item's metadata.
        for (String id : index.taggedItems()) {
            if (!id.startsWith("minecraft:")) {
                ItemInfo item = metadata.get(id);
                Set<String> tags = index.tags(id);
                for (IngredientCategory category : values()) {
                    if ((category == FRUIT || category == VEGETABLE) && MaterialForms.keepsSeparateFromProduce(id)) {
                        continue;
                    }
                    if (MaterialForms.includes(category) && item != null) {
                        continue;
                    }
                    if (category.matchingTag(tags) != null && (!MaterialForms.includes(category)
                            || MaterialForms.validTaggedForm(category, id, null, tags))) {
                        substitutes.computeIfAbsent(category, key -> new HashSet<>()).add(id);
                    }
                }
            }
        }
        for (ItemInfo item : snapshot.items()) {
            if (!ItemNames.modded(item)) {
                continue;
            }
            var match = IngredientClassifier.classify(item, index.tags(item.id()), index);
            if (match != null) {
                substitutes.computeIfAbsent(match.category(), key -> new HashSet<>()).add(item.id());
            }
        }
        return substitutes;
    }

    private static Set<String> unsafeMaterialTags(String namespace, TagIndex index, Map<String, ItemInfo> metadata) {
        var unsafe = new HashSet<String>();
        // A rewrite uses the whole tag, including members that fail form checks.
        var tagForms = new HashMap<String, IngredientCategory>();
        for (IngredientCategory category : List.of(COBBLESTONE, SANDSTONE, BRICK, WOODEN_CHEST,
                WOODEN_BARREL, GLASS, GLASS_PANE, MELON_SLICE, HONEY_BOTTLE, HONEYCOMB, SLIMEBALL)) {
            tagForms.put(category.tag(namespace), category);
        }
        for (String id : index.taggedItems()) {
            for (String tag : index.tags(id)) {
                IngredientCategory category = tagForms.get(tag);
                if (category != null && !MaterialForms.validTaggedForm(category, id, metadata.get(id), index.tags(id))) {
                    unsafe.add(tag);
                }
            }
        }
        return unsafe;
    }

    private static IngredientCategory vanillaCategory(String ingredient, TagIndex index) {
        IngredientCategory category = VANILLA_INGREDIENTS.get(ItemNames.path(ingredient));
        if (category != null) {
            return category;
        }
        String path = ItemNames.path(ingredient);
        Set<String> tags = index.tags(ingredient);
        if (WOOL_NAME.matcher(path).matches()) {
            return WOOL;
        }
        if (PLANK.matchingTag(tags) != null || WoodMaterial.plankFamily(path) != null) {
            return PLANK;
        }
        if (LOG.matchingTag(tags) != null
                || (WoodMaterial.logFamily(path) != null && !path.equals("mushroom_stem"))) {
            return LOG;
        }
        return null;
    }

    private static boolean noSource(String rawJson) {
        return rawJson == null || rawJson.replaceAll("\\s", "").length() <= 2;
    }

    private static boolean inSource(String rawJson, String item) {
        if (rawJson == null) return false;
        if (rawJson.contains('"' + item + '"')) return true;
        return item.startsWith("minecraft:") && rawJson.contains('"' + item.substring("minecraft:".length()) + '"');
    }

    private static String conditionNote(boolean conditional) {
        return conditional ? ". Review only because Fabric load conditions may change on reload." : "";
    }

    private static HardcodedRecipeFinding finding(String tag, RecipeInfo recipe,
            String ingredient, IngredientCategory category, int alternatives, boolean conditional) {
        return new HardcodedRecipeFinding("hardcoded:" + recipe.id() + ":" + ingredient,
                recipe.id(), recipe.modId(), recipe.type(), recipe.resultItem(), recipe.resultCount(),
                ingredient, tag, category.id(), 0.92,
                "Recipe hardcodes vanilla item " + ingredient + " while " + alternatives + " modded "
                        + (alternatives == 1 ? "item belongs" : "items belong")
                        + " to " + category.id() + conditionNote(conditional), recipe.rewritable() && !conditional, null);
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
        add(ingredients, FRUIT, "apple");
        add(ingredients, STONE, "stone");
        add(ingredients, COBBLESTONE, "cobblestone");
        add(ingredients, SANDSTONE, "sandstone");
        add(ingredients, BRICK, "brick");
        add(ingredients, DEEPSLATE, "deepslate", "cobbled_deepslate");
        add(ingredients, PUMPKIN, "pumpkin", "carved_pumpkin");
        add(ingredients, MELON_SLICE, "melon_slice");
        add(ingredients, HONEY_BOTTLE, "honey_bottle");
        add(ingredients, HONEYCOMB, "honeycomb");
        add(ingredients, GLASS, "glass");
        add(ingredients, GLASS_PANE, "glass_pane");
        add(ingredients, LEATHER, "leather");
        add(ingredients, WOODEN_CHEST, "chest");
        add(ingredients, WOODEN_BARREL, "barrel");
        add(ingredients, BOOKSHELF, "bookshelf");
        add(ingredients, SLIMEBALL, "slime_ball");
        add(ingredients, STRING, "string");
        add(ingredients, FEATHER, "feather");
        add(ingredients, BONE, "bone");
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
