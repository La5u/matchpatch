package dev.lasu.matchpatch.core.analyze;

import java.util.Set;
import java.util.regex.Pattern;

import static dev.lasu.matchpatch.core.analyze.ItemNames.tokens;

enum IngredientCategory {
    RAW_FISH("raw_fish", "raw_fishes", "foods/raw_fish",
            "fish|fishes|cod|salmon|trout|tuna|bass|perch|pike|catfish|carp|herring|sardines?|"
                    + "mackerel|anchov(?:y|ies)|tilapia|flounder|halibut|snapper|gar|muskellunge|"
                    + "bluegill|walleye|minnow|guppy|arapaima|piranha|skate|eel|sturgeon|"
                    + "sunfish|swordfish|anglerfish|jellyfish|pufferfish|pollock|grouper|bream|"
                    + "mullet|dogfish|goldfish|crappie|burbot|coelacanth|carp|koi|roe",
            "raw_fish", "fishes/raw"),
    COOKED_FISH("cooked_fish", "cooked_fishes", "foods/cooked_fish", "a^",
            "cooked_fish", "fishes/cooked"),
    MUSHROOM("mushroom", "mushrooms", "mushrooms",
            "mushrooms?|(?:glow)?shrooms?|toadstools?|chanterelles?|morels?|shiitakes?|porcini|enoki|truffles?"),
    FLOUR("flour", "flour", "flours", "flours?", "flours", "flour", "foods/flour"),
    SALT("salt", "salt", "salt", "salt", "salts", "dusts/salt", "foods/salt"),
    MILK("milk", "milk", "drinks/milk", "milk", "foods/milk", "milks", "buckets/milk"),
    BERRY("berry", "berries", "foods/berry",
            "berr(?:y|ies)|(?:straw|rasp|blue|black|cran|elder|goose|mul|huckle|cloud|lingon|"
                    + "sno|snow|sweet|glow|boysen|salmon|wine|bil|logan|acai|buckthorn|juniper)"
                    + "berr(?:y|ies)", "berries", "foods/berries"),
    CHEESE("cheese", "cheese", "foods/cheese",
            "cheeses?|cheddar|gouda|brie|mozzarella|parmesan|ricotta", "cheeses", "cheese"),
    DOUGH("dough", "dough", "foods/dough", "dough", "doughs", "dough"),
    PLANK("plank", "minecraft:planks", "minecraft:planks", "a^", "planks"),
    LOG("log", "minecraft:logs", "minecraft:logs", "a^", "logs", "stripped_logs", "stripped_wood"),
    RAW_MEAT("raw_meat", "raw_meat", "foods/raw_meat",
            "meats?|beef|pork(?:chops?)?|mutton|venison|chicken|rabbit|turkey|duck|"
                    + "boar|bacon|lamb|chevon|goat|bison|bear|frog|sausage",
            "raw_meats", "raw_beef", "raw_pork", "raw_chicken", "raw_mutton", "raw_bacon",
            "foods/raw_beef", "foods/raw_pork", "foods/raw_chicken", "foods/raw_mutton"),
    ORIGINS_MEAT("origins_meat", "origins:meat", "origins:meat", "a^"),
    VEGETABLE("vegetable", "vegetables", "foods/vegetable",
            "vegetables?|carrots?|potato(?:es)?|beetroots?|beets?|onions?|tomato(?:es)?|"
                    + "cabbages?|lettuce|broccoli|cauliflowers?|kale|spinach|celery|"
                    + "cucumbers?|eggplants?|zucchini|squash|(?:bell_)?peppers?|"
                    + "corn|maize|radish(?:es)?|turnips?|leeks?|asparagus|peas?|beans?|okra|"
                    + "garlic|ginger|parsnips?|artichokes?", "vegetables", "foods/vegetables"),
    FRUIT("fruit", "fruits", "foods/fruit",
            "fruits?|apples?|pears?|peach(?:es)?|plums?|cherr(?:y|ies)|grapes?|"
                    + "oranges?|lemons?|limes?|grapefruits?|bananas?|mango(?:es)?|"
                    + "pineapples?|melons?|watermelons?|coconuts?|figs?|pomegranates?|"
                    + "dates?|guavas?|papayas?|kiwis?|apricots?|persimmons?|olives?",
            "fruits", "foods/fruits"),
    WHEAT("wheat", "crops/wheat", "crops/wheat", "a^"),
    EGG("egg", "eggs", "eggs", "a^", "foods/eggs"),
    SUGAR("sugar", "sugar", "sugars", "a^", "sugars", "sugar", "foods/sugar"),
    STONE("stone", "stone", "stones", "a^"),
    COBBLESTONE("cobblestone", "cobblestone", "cobblestones", "a^"),
    SANDSTONE("sandstone", "sandstone", "sandstones", "a^"),
    BRICK("brick", "ingots/brick", "bricks", "a^"),
    DEEPSLATE("deepslate", "stone", "deepslates", "a^"),
    PUMPKIN("pumpkin", "pumpkins", "pumpkins", "a^"),
    MELON_SLICE("melon_slice", "melon_slices", "melon_slices", "a^", "foods/melon_slice", "foods/melon_slices"),
    HONEY_BOTTLE("honey_bottle", "honey_bottles", "drinks/honey", "a^", "bottles/honey", "honey_bottles"),
    HONEYCOMB("honeycomb", "honeycombs", "honeycombs", "a^"),
    GLASS("glass", "glass", "glass_blocks", "a^"),
    GLASS_PANE("glass_pane", "glass_panes", "glass_panes", "a^"),
    WOOL("wool", "minecraft:wool", "minecraft:wool", "a^"),
    LEATHER("leather", "leather", "leathers", "a^"),
    WOODEN_CHEST("wooden_chest", "chests/wooden", "chests/wooden", "a^"),
    WOODEN_BARREL("wooden_barrel", "barrels/wooden", "barrels/wooden", "a^"),
    BOOKSHELF("bookshelf", "bookshelves", "bookshelves", "a^"),
    SLIMEBALL("slimeball", "slimeballs", "slime_balls", "a^"),
    STRING("string", "string", "strings", "a^"),
    FEATHER("feather", "feathers", "feathers", "a^"),
    BONE("bone", "bones", "bones", "a^"),
    ROPE("rope", "rope", "ropes", "a^");

    private final String id;
    private final String forgeTag;
    private final String neoTag;
    private final Pattern name;
    private final Set<String> aliases;

    IngredientCategory(String id, String forgeTag, String neoTag, String names, String... aliases) {
        this.id = id;
        this.forgeTag = forgeTag;
        this.neoTag = neoTag;
        this.name = tokens(names);
        this.aliases = Set.of(aliases);
    }

    String id() {
        return id;
    }

    String tag(String namespace) {
        String tag = "c".equals(namespace) ? neoTag : forgeTag;
        return tag.contains(":") ? tag : namespace + ":" + tag;
    }

    boolean nameMatches(String name) {
        return this.name.matcher(name).find();
    }

    boolean wholeNameMatches(String name) {
        return this.name.matcher(name).matches();
    }

    String matchingTag(Set<String> tags) {
        return tags.stream().filter(this::matchesTag).findFirst().orElse(null);
    }

    private boolean matchesTag(String tag) {
        if (tag.equals(tag("forge")) || tag.equals(tag("c"))) {
            return true;
        }
        String namespace = ItemNames.namespace(tag);
        String path = ItemNames.path(tag);
        if (!namespace.equals("c") && !namespace.equals("forge")) {
            return false;
        }
        // A child tag can establish an item's category even when its parent is missing.
        do {
            if (path.equals(forgeTag) || path.equals(neoTag) || aliases.contains(path)) {
                return true;
            }
            int separator = path.lastIndexOf('/');
            path = separator == -1 ? "" : path.substring(0, separator);
        } while (!path.isEmpty());
        return false;
    }
}
