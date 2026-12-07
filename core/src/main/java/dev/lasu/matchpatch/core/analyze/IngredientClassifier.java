package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static dev.lasu.matchpatch.core.analyze.IngredientCategory.*;
import static dev.lasu.matchpatch.core.analyze.ItemNames.tokens;

final class IngredientClassifier {
    private static final Pattern NON_INGREDIENT = tokens(
            "spawn_eggs?|blocks?|bricks?|swords?|armor|armour|potions?|crates?|"
                    + "bags?|sacks?|barrels?|baskets?|boxes?|bundles?|seeds?|saplings?|leaves|baits?|rods?|"
                    + "helmets?|chestplates?|boots?|leggings?|pickaxes?|shovels?|banner_patterns?|cannons?|boats?|ores?|"
                    + "shields?|statues?|troph(?:y|ies)|dyes?|hats?|chairs?|fences?|"
                    + "stairs?|slabs?|doors?|trapdoors?|signs?|buttons?|pressure_plates?|teeth|tooth|claws?|bones?|hides?|pelts?|fur|scales?|"
                    + "shells?|skulls?|heads?|leather|feathers?|spines?|fins?|gills?|potted|frames?|wallpapers?|wreaths?|"
                    + "beds?|shel(?:f|ves)|bookshel(?:f|ves)|lamps?|tables?|wardrobes?|windows?|terrariums?|"
                    + "sheets?|carpets?|slime|fossils?|pellets?|dusts?|feed|bunting|awnings?|cables?|paint|costumes?|branch(?:es)?|strung");
    private static final Pattern DISH = tokens(
            "stews?|soups?|pies?|tarts?|sandwich(?:es)?|salads?|cakes?|cookies?|muffins?|"
                    + "jams?|jell(?:y|ies)|sauces?|juices?|smoothies?|yogurts?|yoghurts?|"
                    + "broth|casseroles?|burgers?|tacos?|pizzas?|skewers?|oil|meals?|filings|"
                    + "wraps?|sushi|curr(?:y|ies)|cand(?:y|ies)|golden|glistening|"
                    + "poisonous|candied|ice_cream|macaroni|noodles?|pasta|bread|toast|rotten|"
                    + "wellington|alfredo|teriyaki|patt(?:y|ies)|braised|stuffed|wrapped|cupcakes?|glazed|"
                    + "rolls?|fish_sticks?|sausage_and_potatoes|inasal|"
                    + "coffee|tea|wine|ciders?|popsicles?|cheesecakes?|chocolate|custards?|oatmeal|grits");
    private static final Pattern BAKING_FLOUR = Pattern.compile("(?:wheat|rye|rice|corn|maize|barley|oat|potato|soy|buckwheat)_flours?");
    private static final Pattern BAKING_DOUGH = Pattern.compile("(?:pizza|bread|wheat|rye|sweet|raw|plain)_dough");
    private static final Pattern RAW = tokens("raw|uncooked");
    private static final Pattern COOKED = tokens("cooked|grilled|roasted|smoked|baked|fried|dried|jerky|roast");
    private static final Pattern SALT_NAME = tokens("sea_salt|rock_salt|alpine_salt");
    private static final Pattern COOKED_MEAT_TAG = Pattern.compile(
            "(?:forge|c):(?:foods/)?cooked_(?:meats?|beef|pork|chicken|mutton|bacon|rabbit|venison)(?:/.*)?");
    private static final Set<String> EQUIPMENT_TAGS = Set.of("curios:head", "curios:hat", "accessories:hat");
    private static final Pattern RAW_MEAT_NAME = Pattern.compile("raw_(?:.+_)?(?:meat(?:_cuts)?|sausage)");
    private static final Pattern MUSHROOM_NAME = Pattern.compile(
            "(?:[a-z0-9]+_)?(?:mushrooms?|(?:glow)?shrooms?|toadstools?)");
    private static final Pattern PRODUCE_PREFIX = Pattern.compile(
            "^(?:green|red|yellow|white|black|wild|desert|bloom|blood|sweet|ripe)_");
    private static final Pattern PRODUCE_CUT = Pattern.compile("_slice$");
    private static final Pattern CONTAINER = tokens("buckets?|bowls?|bottles?|jars?");
    private static final Pattern MILK_CONTAINER = Pattern.compile(
            "(?:.*_)?milk(?:_(?:bucket|bottle|jar))?|(?:bucket|bottle|jar)_of_(?:.*_)?milk");
    private static final List<String> MILK_TAGS = List.of("c:drinks/milk", "c:foods/milk");
    private static final Pattern EGG_NAME = Pattern.compile("(?:[\\p{L}\\p{N}]+_)*eggs?");
    private static final Pattern POULTRY_EGG = Pattern.compile(
            "(?:(?:raw|chicken|duck|goose|guinea_fowl|ostrich|peacock|quail|swan|turkey)_)?eggs?");
    private static final Set<String> FISH_TAGS = Set.of("minecraft:fishes", "forge:fishes", "c:fishes");
    private static final Pattern MEAT_OR_FISH_TAG = Pattern.compile(
            "(?:forge|c):(?:foods/)?(?:(?:raw|cooked)_)?(?:meats?|fish(?:es)?|seafood)(?:/.*)?");
    private static final Pattern STEAK_NAME = Pattern.compile("(?:(?:raw|cooked)_)?steaks?");
    private static final Pattern MEAT_SUBSTITUTE_NAME = tokens(
            "vegetarian|vegan|veggie|mock|imitation|fake|meatless|plant|soya?|tofu|tempeh|seitan|"
                    + "mushrooms?|fungus|jackfruit|chicken_of_the_woods");
    private static final Pattern MEAT_SUBSTITUTE_TAG = Pattern.compile(
            "(?:forge|c):(?:foods/)?(?:vegetarian|vegan|meat_substitutes|plant_based)(?:/.*)?");
    private static final List<IngredientCategory> PRODUCE = List.of(VEGETABLE, FRUIT);
    private static final List<IngredientCategory> FOOD_CATEGORIES =
            List.of(MUSHROOM, FLOUR, SALT, CHEESE, DOUGH, RAW_MEAT, BERRY, VEGETABLE, FRUIT);

    private IngredientClassifier() {}

    static String milkTag(String namespace, TagIndex index) {
        if ("c".equals(namespace)) {
            return MILK_TAGS.stream()
                    .filter(tag -> index.members(tag).contains("minecraft:milk_bucket"))
                    .findFirst().orElse(MILK.tag(namespace));
        }
        return MILK.tag(namespace);
    }

    static Match classify(ItemInfo item, Set<String> tags, TagIndex index) {
        Names names = new Names(item);
        if (PLANK.matchingTag(tags) != null || WoodMaterial.looksLikePlank(item, tags, index.itemIds())) {
            return match(PLANK, item, tags, "Wood plank name");
        }
        if (LOG.matchingTag(tags) != null || WoodMaterial.looksLikeLog(item, tags, index.itemIds())) {
            return match(LOG, item, tags, "Log, wood, or stem name");
        }
        Match material = MaterialForms.classify(item, tags, index);
        if (material != null || MaterialForms.keepsSeparateFromProduce(item.id())) {
            return material;
        }
        if (names.matches(NON_INGREDIENT) || tags.stream().anyMatch(EQUIPMENT_TAGS::contains)) {
            return null;
        }
        if (!item.isBlockItem() && (names.matchesEntire(MILK_CONTAINER) || MILK.matchingTag(tags) != null)
                && !names.matches(DISH)) {
            return match(MILK, item, tags, "Milk ingredient name");
        }
        if (names.matches(CONTAINER)) {
            return null;
        }
        if (!item.isBlockItem() && names.matchesEntire(BAKING_DOUGH)) {
            return match(DOUGH, item, tags, "Baking dough name");
        }
        if (names.matches(DISH) || tags.contains("farmersdelight:meals")) {
            return null;
        }
        if (!item.isBlockItem() && names.matchesEntire(BAKING_FLOUR)) {
            return match(FLOUR, item, tags, "Baking flour name");
        }
        boolean cooked = names.matches(COOKED);
        String fishTag = tags.stream().filter(FISH_TAGS::contains).findFirst().orElse(null);
        boolean cookedFish = COOKED_FISH.matchingTag(tags) != null;
        boolean rawFish = RAW_FISH.matchingTag(tags) != null;
        if (!item.isBlockItem() && (cookedFish || rawFish || fishTag != null
                || ((item.isFood() || names.matches(RAW)) && names.matches(RAW_FISH)))) {
            IngredientCategory category = cookedFish || (!rawFish && cooked)
                    ? COOKED_FISH : RAW_FISH;
            if (fishTag != null && category.matchingTag(tags) == null) {
                String reason = item.isFood() && names.matches(RAW_FISH)
                        ? "Edible item matching fish naming pattern; in #" + fishTag
                        : "Item in #" + fishTag + " with " + (category == RAW_FISH ? "raw" : "cooked")
                                + " fish characteristics";
                return new Match(category, 0.95, reason);
            }
            return match(category, item, tags, "Fish naming pattern");
        }

        if (!cooked && (EGG.matchingTag(tags) != null || looksLikeCulinaryEgg(item, names, tags, index))) {
            return match(EGG, item, tags, "Culinary egg name");
        }
        // Broad produce tags sometimes contain items of a more specific category.
        if (!cooked && (!item.isBlockItem() || item.isFood())) {
            if (BERRY.matchingTag(tags) != null || names.matchesProduce(BERRY)) {
                return match(BERRY, item, tags, "Ingredient name matches berry");
            }
            for (IngredientCategory category : PRODUCE) {
                if (names.matchesProduce(category)) {
                    return match(category, item, tags, "Ingredient name matches " + category.id());
                }
            }
        }
        boolean cookedMeat = tags.stream().anyMatch(tag -> COOKED_MEAT_TAG.matcher(tag).matches());
        for (IngredientCategory category : FOOD_CATEGORIES) {
            if (category == RAW_MEAT && cookedMeat) {
                continue;
            }
            if (item.isBlockItem() && category != MUSHROOM && !item.isFood()) {
                continue;
            }
            if (cooked && (category == RAW_MEAT || category == VEGETABLE || category == FRUIT
                    || category == BERRY || category == MUSHROOM)) {
                continue;
            }
            boolean named = switch (category) {
                case MUSHROOM -> names.matchesEntire(MUSHROOM_NAME) || names.matchesWhole(category);
                case RAW_MEAT -> names.matchesEntire(RAW_MEAT_NAME)
                        || names.matchesWhole(category) || (item.isFood() && names.matches(category));
                case SALT -> names.matchesWhole(category) || names.matchesEntire(SALT_NAME);
                default -> names.matchesWhole(category);
            };
            if (category.matchingTag(tags) != null || named) {
                return match(category, item, tags, "Ingredient name matches " + category.id());
            }
        }

        if (!item.isBlockItem()) {
            if ("wheat".equals(names.id()) || WHEAT.matchingTag(tags) != null) {
                return match(WHEAT, item, tags, "Wheat crop name");
            }
            if ("sugar".equals(names.id()) || SUGAR.matchingTag(tags) != null) {
                return match(SUGAR, item, tags, "Sugar ingredient name");
            }
        }
        return null;
    }

    private static boolean looksLikeCulinaryEgg(ItemInfo item, Names names, Set<String> tags, TagIndex index) {
        return !item.isBlockItem() && names.matchesEntire(EGG_NAME)
                && (names.matchesEntire(POULTRY_EGG) || item.isFood()
                        || tags.stream().anyMatch(tag -> index.members(tag).contains("minecraft:egg")));
    }

    static Match classifyOriginsMeat(ItemInfo item, Set<String> tags) {
        if (!item.isFood()) {
            return null;
        }
        Names names = new Names(item);
        if (names.matches(NON_INGREDIENT) || names.matches(CONTAINER) || names.matches(MEAT_SUBSTITUTE_NAME)
                || names.matchesProduce(VEGETABLE) || names.matchesProduce(FRUIT) || names.matchesWhole(BERRY)
                || tags.stream().anyMatch(tag -> MEAT_SUBSTITUTE_TAG.matcher(tag).matches())) {
            return null;
        }
        String foodTag = tags.stream().filter(tag -> FISH_TAGS.contains(tag)
                || COOKED_MEAT_TAG.matcher(tag).matches() || MEAT_OR_FISH_TAG.matcher(tag).matches())
                .findFirst().orElseGet(() -> RAW_MEAT.matchingTag(tags));
        if (foodTag != null) {
            return new Match(ORIGINS_MEAT, 0.97, "Edible item in #" + foodTag);
        }
        if (!names.matches(DISH) && (names.matches(RAW_MEAT) || names.matches(RAW_FISH)
                || names.matchesEntire(STEAK_NAME))) {
            return match(ORIGINS_MEAT, item, tags, "Meat or fish naming pattern");
        }
        return null;
    }

    private static Match match(IngredientCategory category, ItemInfo item, Set<String> tags, String message) {
        String existing = category.matchingTag(tags);
        if (existing != null) {
            return new Match(category, 0.97, "Item in #" + existing);
        }
        if (item.isFood() && item.nutrition() > 0) {
            return new Match(category, 0.89, message + " and item restores " + item.nutrition() + " hunger");
        }
        double confidence = category == PLANK || category == LOG ? 0.94 : 0.82;
        return new Match(category, confidence, message);
    }

    record Match(IngredientCategory category, double confidence, String reason) {}

    private record Names(String id, String display) {
        Names(ItemInfo item) {
            this(ItemNames.normalize(ItemNames.basename(item.id())), ItemNames.normalize(item.displayName()));
        }

        boolean matches(Pattern pattern) {
            return pattern.matcher(id).find() || pattern.matcher(display).find();
        }

        boolean matches(IngredientCategory category) {
            return category.nameMatches(id) || category.nameMatches(display);
        }

        boolean matchesWhole(IngredientCategory category) {
            return category.wholeNameMatches(id) || category.wholeNameMatches(display);
        }

        boolean matchesProduce(IngredientCategory category) {
            return category.wholeNameMatches(produceName(id)) || category.wholeNameMatches(produceName(display));
        }

        private static String produceName(String name) {
            return PRODUCE_CUT.matcher(PRODUCE_PREFIX.matcher(name).replaceFirst("")).replaceFirst("");
        }

        boolean matchesEntire(Pattern pattern) {
            return pattern.matcher(id).matches() || pattern.matcher(display).matches();
        }
    }
}
