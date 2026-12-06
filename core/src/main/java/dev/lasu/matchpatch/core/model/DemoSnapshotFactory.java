package dev.lasu.matchpatch.core.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An illustrative pack with intentionally incomplete tags and unpatched recipes.
 */
public final class DemoSnapshotFactory {
    private DemoSnapshotFactory() {}

    public static RegistrySnapshot create() {
        return create("1.20.1");
    }

    public static RegistrySnapshot create(String mcVersion) {
        boolean neoForge = switch (mcVersion) {
            case "1.20.1" -> false;
            case "1.21.1" -> true;
            default -> throw new IllegalArgumentException("Unsupported Minecraft version: " + mcVersion);
        };
        String tagNamespace = neoForge ? "c" : "forge";
        String rawFish = neoForge ? "c:foods/raw_fish" : "forge:raw_fishes";
        String cookedFish = neoForge ? "c:foods/cooked_fish" : "forge:cooked_fishes";
        String dough = neoForge ? "c:foods/dough" : "forge:dough";
        String mushrooms = tagNamespace + ":mushrooms";
        String onion = tagNamespace + ":crops/onion";
        String tomato = tagNamespace + ":crops/tomato";

        List<ModInfo> mods = List.of(
                new ModInfo("minecraft", "Minecraft", mcVersion),
                new ModInfo("aquaculture", "Aquaculture 2", neoForge ? "2.7.0" : "2.5.5"),
                new ModInfo("tide", "Tide", "1.5.0"),
                new ModInfo("farmersdelight", "Farmer's Delight", neoForge ? "1.3.4" : "1.2.9"),
                new ModInfo("bakery", "[Let's Do] Bakery", neoForge ? "2.0.4" : "1.1.15"),
                new ModInfo("biomesoplenty", "Biomes O' Plenty", neoForge ? "21.1.0.13" : "18.0.0.598"),
                new ModInfo("mcwfurnitures", "Macaw's Furniture", "3.4.1")
        );
        List<ItemInfo> items = List.of(
                food("minecraft:cod", "Raw Cod", 2, 0.1, "minecraft:fishes", rawFish),
                food("minecraft:salmon", "Raw Salmon", 2, 0.1, "minecraft:fishes", rawFish),
                food("minecraft:cooked_cod", "Cooked Cod", 5, 0.6, "minecraft:fishes", cookedFish),
                item("minecraft:brown_mushroom", "Brown Mushroom", true, mushrooms),
                item("minecraft:red_mushroom", "Red Mushroom", true, mushrooms),
                item("minecraft:sugar", "Sugar", false),
                item("minecraft:water_bucket", "Water Bucket", false),
                item("minecraft:bowl", "Bowl", false),
                item("minecraft:oak_planks", "Oak Planks", true, "minecraft:planks"),
                item("minecraft:oak_log", "Oak Log", true, "minecraft:logs", "minecraft:oak_logs"),
                item("minecraft:spruce_planks", "Spruce Planks", true, "minecraft:planks"),
                item("minecraft:spruce_log", "Spruce Log", true, "minecraft:logs", "minecraft:spruce_logs"),

                food("aquaculture:atlantic_cod", "Atlantic Cod", 2, 0.1, "minecraft:fishes"),
                food("aquaculture:muskellunge", "Muskellunge", 2, 0.1, "minecraft:fishes"),
                food("aquaculture:rainbow_trout", "Rainbow Trout", 2, 0.1, "minecraft:fishes"),
                food("aquaculture:tuna", "Tuna", 2, 0.1, "minecraft:fishes"),
                item("aquaculture:atlantic_cod_bucket", "Bucket of Atlantic Cod", false),
                item("aquaculture:atlantic_cod_spawn_egg", "Atlantic Cod Spawn Egg", false),

                food("tide:trout", "Rainbow Trout", 2, 0.1, "minecraft:fishes"),
                food("tide:tuna", "Tuna", 2, 0.1, "minecraft:fishes"),
                food("tide:yellow_perch", "Yellow Perch", 2, 0.1, "minecraft:fishes", rawFish),
                food("tide:cooked_fish", "Cooked Fish", 5, 0.6, "minecraft:fishes"),
                food("tide:fish_stew", "Fish Stew", 8, 0.6),
                item("tide:surface_loot_crate", "Wooden Crate", true),

                food("farmersdelight:cod_slice", "Raw Cod Slice", 1, 0.1, "minecraft:fishes", rawFish),
                food("farmersdelight:onion", "Onion", 1, 0.3, onion),
                food("farmersdelight:tomato", "Tomato", 1, 0.3, tomato),
                food("farmersdelight:tomato_sauce", "Tomato Sauce", 4, 0.6),
                food("farmersdelight:fish_stew", "Fish Stew", 12, 0.8),
                food("farmersdelight:wheat_dough", "Wheat Dough", 1, 0.3, dough),

                item("bakery:dough", "Dough", false),
                item("bakery:yeast", "Yeast", false),
                food("bakery:strawberry", "Strawberry", 2, 0.2),
                food("bakery:strawberry_tart", "Strawberry Tart", 6, 0.6),

                item("biomesoplenty:mahogany_planks", "Mahogany Planks", true, "minecraft:planks"),
                item("biomesoplenty:mahogany_log", "Mahogany Log", true, "minecraft:logs"),
                item("biomesoplenty:jacaranda_planks", "Jacaranda Planks", true, "minecraft:planks"),
                item("biomesoplenty:jacaranda_log", "Jacaranda Log", true, "minecraft:logs"),
                item("biomesoplenty:glowshroom", "Glowshroom", true),
                item("biomesoplenty:glowshroom_block", "Glowshroom Block", true),

                item("mcwfurnitures:oak_chair", "Oak Chair", true),
                item("mcwfurnitures:oak_table", "Oak Table", true),
                item("mcwfurnitures:oak_bookshelf", "Oak Bookshelf", true),
                item("mcwfurnitures:oak_coffee_table", "Oak Coffee Table", true),
                item("mcwfurnitures:spruce_chair", "Spruce Chair", true),
                item("mcwfurnitures:spruce_table", "Spruce Table", true)
        );

        String resultItemKey = neoForge ? "id" : "item";
        List<RecipeInfo> recipes = List.of(
                recipe("farmersdelight:cooking/fish_stew", "farmersdelight:cooking",
                        "farmersdelight:fish_stew", 1,
                        List.of(ingredient("item", "minecraft:cod"),
                                ingredient("item", "farmersdelight:tomato_sauce"), ingredient("tag", onion)),
                        """
                        {
                          "type": "farmersdelight:cooking",
                          "ingredients": [
                            {"item": "minecraft:cod"},
                            {"item": "farmersdelight:tomato_sauce"},
                            {"tag": "%s"}
                          ],
                          "experience": 1.0,
                          "cookingtime": 200,
                          "recipe_book_tab": "meals",
                          "result": {"%s": "farmersdelight:fish_stew", "count": 1}
                        }
                        """.formatted(onion, resultItemKey)),
                recipe("bakery:yeast", "minecraft:crafting_shapeless", "bakery:yeast", 2,
                        List.of(ingredient("item", "minecraft:water_bucket"),
                                ingredient("item", "minecraft:sugar"), ingredient("item", "minecraft:brown_mushroom")),
                        """
                        {
                          "type": "minecraft:crafting_shapeless",
                          "ingredients": [
                            {"item": "minecraft:water_bucket"},
                            {"item": "minecraft:sugar"},
                            {"item": "minecraft:brown_mushroom"}
                          ],
                          "result": {"%s": "bakery:yeast", "count": 2}
                        }
                        """.formatted(resultItemKey)),
                recipe("mcwfurnitures:oak_coffee_table", "minecraft:crafting_shaped",
                        "mcwfurnitures:oak_coffee_table", 1,
                        List.of(new IngredientRef("item", "minecraft:oak_planks", 3),
                                new IngredientRef("item", "minecraft:oak_log", 2)),
                        """
                        {
                          "type": "minecraft:crafting_shaped",
                          "pattern": ["PPP", "L L"],
                          "key": {"P": {"item": "minecraft:oak_planks"}, "L": {"item": "minecraft:oak_log"}},
                          "result": {"%s": "mcwfurnitures:oak_coffee_table", "count": 1}
                        }
                        """.formatted(resultItemKey))
        );

        Map<String, List<String>> tags = new LinkedHashMap<>();
        for (ItemInfo item : items) {
            for (String tag : item.tags()) {
                tags.computeIfAbsent(tag, ignored -> new ArrayList<>()).add(item.id());
            }
        }
        tags.replaceAll((tag, members) -> List.copyOf(members));
        return new RegistrySnapshot(mcVersion, neoForge ? "neoforge" : "forge", tagNamespace,
                "2026-12-06T18:00:00Z", mods, items, tags, recipes);
    }

    private static ItemInfo food(String id, String name, int nutrition, double saturation, String... tags) {
        return new ItemInfo(id, namespace(id), name, true, nutrition, saturation, false, List.of(tags));
    }

    private static ItemInfo item(String id, String name, boolean block, String... tags) {
        return new ItemInfo(id, namespace(id), name, false, 0, 0, block, List.of(tags));
    }

    private static IngredientRef ingredient(String kind, String value) {
        return new IngredientRef(kind, value, 1);
    }

    private static RecipeInfo recipe(String id, String type, String resultItem, int resultCount,
                                     List<IngredientRef> ingredients, String rawJson) {
        return new RecipeInfo(id, namespace(id), type, resultItem, resultCount, ingredients, rawJson);
    }

    private static String namespace(String id) {
        return id.substring(0, id.indexOf(':'));
    }
}
