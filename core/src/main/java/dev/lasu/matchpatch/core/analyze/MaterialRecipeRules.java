package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.RecipeInfo;
import java.util.regex.Pattern;

import static dev.lasu.matchpatch.core.analyze.ItemNames.tokens;

final class MaterialRecipeRules {
    private static final Pattern PROCESSING = tokens(
            "stonecutting|polishing|smelting|blasting|milling|crushing|grinding|sawing|cutting|haunting|"
                    + "emptying|filling|salvaging|compacting|pressing|recycling|recoloring|dyeing");
    private static final Pattern STONE_UTILITY = tokens(
            "stone_?cutter|mason(?:ry)?(?:_workbench|_table|_bench|_station)?|workbench|workstation|"
                    + "furnace|smoker|kiln|grinder|millstone|ore_grinder|"
                    + "repeater|comparator|dispenser|dropper|piston|observer|crank|turn_?table|relayer|"
                    + "redstone_contact|randomizer|engine|machine|alchemist_table");
    private static final Pattern STONE_TOOL = tokens("pickaxe|axe|shovel|hoe|sword|hammer|chisel");
    private static final Pattern STONE_FINISH = tokens(
            "polished|smooth|chiseled|reinforced|infested|mossy|cut|pavers?|tiles?|bricks?|"
                    + "stairs?|slabs?|pillars?|walls?|trim|troph(?:y|ies)|statues?|checker|facade");
    private static final Pattern STONE_NAME = tokens("cobblestone|sandstone|deepslate|blackstone|cobbled|stone");
    private static final Pattern GENERIC_STONE_NAME = tokens("stone_(?:cutter|pickaxe|axe|shovel|hoe|sword|hammer|chisel)");
    private static final Pattern COLOR = tokens(
            "white|orange|magenta|light_blue|yellow|lime|pink|gray|grey|light_gray|cyan|"
                    + "purple|blue|brown|green|red|black");
    private static final Pattern COLOR_SENSITIVE = tokens(
            "beds?|carpets?|banners?|concrete|dyes?|wool|dyeing|recoloring|recolouring|"
                    + "cushions?|sheets?|curtains?|flags?|bunting|hammocks?|sleeping_bags?");
    private static final Pattern WOOL_UTILITY = tokens(
            "machine|workbench|workstation|device|gadget|filter|insulation|padding|wheel|damper|dampener|soundproofing");
    private static final Pattern GLASS_UTILITY = tokens(
            "machine|workbench|workstation|device|gadget|engine|glassblower|glassblowing|"
                    + "alchemist_table|oceanographer_table|(?:fluid|encased)_pipe");
    private static final Pattern GLASS_FINISH = tokens(
            "tinted|stained|one_way|reinforced|hardened|clear|frosted|etched|framed|mosaic|tiled|soundproof");
    private static final Pattern STORAGE_VARIANT = tokens(
            "trapped|ender|shulker|lootr|loot|locked|reinforced|personal|private|mimic");
    private static final Pattern BRICK_FINISH = tokens("bricks|brick_block|brick_slab|brick_stairs|brick_wall");
    private static final Pattern WOOD_SHELF_VARIANT = tokens("chiseled|decorative|bookshelves|bookshelf|endtable");
    private static final Pattern BONE_IDENTITY = tokens(
            "soup|sopa|stew|broth|ribs|steak|wallpaper|wainscoting|troph(?:y|ies)|eye|shel(?:f|ves)");
    private static final Pattern HONEY_STORAGE = tokens("honey_blocks?|honeycomb_blocks?");
    private static final Pattern BACKPACK = tokens("backpack");

    private MaterialRecipeRules() {}

    static boolean preservesIdentity(RecipeInfo recipe, String ingredient, IngredientCategory category) {
        String type = recipe.type() == null ? "" : ItemNames.path(recipe.type());
        String result = recipe.resultItem() == null ? "" : ItemNames.path(recipe.resultItem());
        String name = ItemNames.basename(recipe.id());
        if (result.isEmpty() || PROCESSING.matcher(type).find() || PROCESSING.matcher(name).find()) {
            return true;
        }
        return switch (category) {
            case STONE, COBBLESTONE, SANDSTONE, DEEPSLATE -> !genericStoneCraft(type, result, name);
            case BRICK -> !crafting(type) || matches(BRICK_FINISH, result, name);
            // The common tag includes whole and carved blocks. Fixed pumpkin inputs
            // can distinguish food, helmets and decoration.
            case PUMPKIN -> true;
            case WOOL -> !crafting(type) || !WOOL_UTILITY.matcher(result).find() || matches(COLOR, result, name)
                    || matches(COLOR_SENSITIVE, result, name) || coloredCompanion(recipe, ingredient);
            case GLASS, GLASS_PANE -> !crafting(type) || !GLASS_UTILITY.matcher(result).find()
                    || matches(COLOR, result, name) || matches(GLASS_FINISH, result, name);
            case WOODEN_CHEST, WOODEN_BARREL -> !crafting(type) || matches(STORAGE_VARIANT, result, name);
            case BOOKSHELF -> !crafting(type) || matches(WOOD_SHELF_VARIANT, result, name);
            case MELON_SLICE -> BACKPACK.matcher(type).find();
            case HONEY_BOTTLE, HONEYCOMB -> HONEY_STORAGE.matcher(result).find() || BACKPACK.matcher(type).find();
            case BONE -> !crafting(type) || matches(BONE_IDENTITY, result, name);
            case LEATHER, SLIMEBALL, STRING, FEATHER, ROPE -> !crafting(type);
            default -> false;
        };
    }

    static String deepslateUtilityTag(RecipeInfo recipe) {
        String result = recipe.resultItem() == null ? "" : ItemNames.path(recipe.resultItem());
        return STONE_TOOL.matcher(result).find() ? "minecraft:stone_tool_materials" : "minecraft:stone_crafting_materials";
    }

    private static boolean genericStoneCraft(String type, String result, String name) {
        return crafting(type) && !matches(STONE_FINISH, result, name)
                && !matches(STONE_NAME, GENERIC_STONE_NAME.matcher(result).replaceAll("_"),
                        GENERIC_STONE_NAME.matcher(name).replaceAll("_"))
                && (STONE_UTILITY.matcher(result).find() || STONE_TOOL.matcher(result).find());
    }

    private static boolean coloredCompanion(RecipeInfo recipe, String wool) {
        return recipe.ingredients().stream().map(input -> ItemNames.path(input.value()))
                .anyMatch(path -> !path.equals(ItemNames.path(wool))
                        && (path.endsWith("_dye") || COLOR.matcher(path).find()));
    }

    private static boolean crafting(String type) {
        return type.equals("crafting_shaped") || type.equals("crafting_shapeless")
                || type.equals("shaped") || type.equals("shapeless");
    }

    private static boolean matches(Pattern pattern, String result, String name) {
        return pattern.matcher(result).find() || pattern.matcher(name).find();
    }
}
