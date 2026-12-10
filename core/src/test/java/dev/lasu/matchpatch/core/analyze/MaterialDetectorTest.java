package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class MaterialDetectorTest {
    @ParameterizedTest
    @CsvSource({
            "limestone, true, c:stones, stone, forge:stone",
            "moon_cobblestone, true, c:cobblestones, cobblestone, forge:cobblestone",
            "rose_sandstone, true, c:sandstones, sandstone, forge:sandstone",
            "silt_brick, false, c:bricks, brick, forge:ingots/brick",
            "void_slate, true, c:deepslates, deepslate, forge:stone",
            "autumn_pumpkin, true, c:pumpkins, pumpkin, forge:pumpkins",
            "duskmelon_slice, false, c:melon_slices, melon_slice, forge:melon_slices",
            "clover_honey_bottle, false, c:drinks/honey, honey_bottle, forge:honey_bottles",
            "clover_honeycomb, false, c:honeycombs, honeycomb, forge:honeycombs",
            "fused_glass, true, c:glass_blocks, glass, forge:glass",
            "fused_glass_pane, true, c:glass_panes, glass_pane, forge:glass_panes",
            "elk_leather, false, c:leathers, leather, forge:leather",
            "cedar_chest, true, c:chests/wooden, wooden_chest, forge:chests/wooden",
            "cedar_barrel, true, c:barrels/wooden, wooden_barrel, forge:barrels/wooden",
            "cedar_bookshelf, true, c:bookshelves, bookshelf, forge:bookshelves",
            "blue_slime_ball, false, c:slime_balls, slimeball, forge:slimeballs",
            "linen_string, false, c:strings, string, forge:string",
            "goose_feather, false, c:feathers, feather, forge:feathers",
            "elk_bone, false, c:bones, bone, forge:bones",
            "hemp_rope, true, c:ropes, rope, forge:rope"
    })
    void mapsCommonTagsToForge(String name, boolean block, String evidence, String category, String target) {
        var item = item(name, block, evidence);
        var findings = UntaggedLookalikeDetector.detect(snapshot("forge", List.of(item), List.of()));
        var finding = assertSingle(findings);
        assertEquals(category, finding.category());
        assertEquals(target, finding.suggestedTag());

        assertTrue(UntaggedLookalikeDetector.detect(snapshot("c", List.of(item), List.of())).isEmpty());
    }

    @ParameterizedTest
    @CsvSource({
            "fused_glass_pane, true, forge:glass",
            "fused_glass, true, forge:glass_panes",
            "silt_brick, true, forge:ingots/brick",
            "silt_brick_block, true, c:bricks",
            "slime_block, true, c:slime_balls",
            "blue_honey_block, true, c:honeycombs",
            "blue_honey_block, true, c:drinks/honey",
            "cedar_trapped_chest, true, c:chests/wooden",
            "cedar_ender_chest, true, c:chests/wooden",
            "shulker_chest, true, c:chests/wooden",
            "iron_chest, true, c:chests/wooden",
            "fermentation_barrel, true, c:barrels/wooden",
            "chiseled_bookshelf, true, c:bookshelves",
            "hemp_rope_ladder, true, c:ropes",
            "lapis_wool_carpet, true, minecraft:wool",
            "dark_deepslate_bricks, true, forge:stone",
            "kelp_glass_pane, true, none",
            "elk_leather, false, none"
    })
    void rejectsWrongFormsAndRequiresStapleTags(String name, boolean block, String evidence) {
        var item = item(name, block, evidence);
        assertTrue(UntaggedLookalikeDetector.detect(snapshot("forge", List.of(item), List.of())).isEmpty());
    }

    @Test
    void wholeAndCarvedPumpkinsAndMelonSlicesStayOutOfBroadProduce() {
        var whole = item("winter_pumpkin", true, "forge:vegetables");
        var carved = item("winter_carved_pumpkin", true, "forge:vegetables");
        var slice = item("duskmelon_slice", false, "forge:fruits");
        var dish = item("stuffed_pumpkin", true, "forge:vegetables");
        var seeds = item("pumpkin_seeds", false, "forge:pumpkins");
        var snapshot = snapshot("forge", List.of(whole, carved, slice, dish, seeds), List.of(
                recipe("salad", "crafting_shapeless", "apple"),
                recipe("smoothie", "crafting_shapeless", "melon_slice"),
                recipe("pie", "crafting_shapeless", "pumpkin"),
                recipe("helmet", "crafting_shaped", "carved_pumpkin")));
        assertEquals(Map.of(whole.id(), "pumpkin", carved.id(), "pumpkin", slice.id(), "melon_slice",
                        seeds.id(), "seed"),
                UntaggedLookalikeDetector.detect(snapshot).stream()
                        .collect(Collectors.toMap(UntaggedFinding::itemId, UntaggedFinding::category)));
        assertEquals("melon_slice", assertSingle(HardcodedVanillaDetector.detect(snapshot)).category());
    }

    @Test
    void chippedPumpkinDecorationsDoNotBecomeRecipeIngredients() {
        var items = List.of(
                new ItemInfo("chipped:nether_pumpkin", "chipped", "Nether Pumpkin", false, 0, 0, true,
                        List.of("chipped:pumpkin")),
                new ItemInfo("chipped:anguished_carved_pumpkin", "chipped", "Anguished Carved Pumpkin", false, 0, 0,
                        true, List.of("chipped:carved_pumpkin")));
        assertTrue(UntaggedLookalikeDetector.detect(snapshot("forge", items, List.of())).isEmpty());
        assertTrue(UntaggedLookalikeDetector.detect(snapshot("c", items, List.of())).isEmpty());
    }

    @Test
    void masonAndOtherUtilityCraftsUseFormSpecificStoneAndBrickTags() {
        var items = List.of(item("limestone", true, "c:stones"),
                item("moon_cobblestone", true, "c:cobblestones"),
                item("rose_sandstone", true, "c:sandstones"),
                item("silt_brick", false),
                item("ashen_deepslate", true, "forge:stone"),
                item("cobbled_ashen_deepslate", true, "minecraft:stone_crafting_materials", "minecraft:stone_tool_materials"));
        var recipes = List.of(recipe("stonecutter", "crafting_shaped", "stone"),
                recipe("mason_workbench", "crafting_shaped", "brick"),
                recipe("furnace", "crafting_shaped", "cobblestone"),
                recipe("sandstone", "stonecutting", "sandstone"),
                recipe("brickwork_station", "crafting_shaped", "sandstone"),
                recipe("kiln", "crafting_shaped", "deepslate", "furnace"),
                recipe("machine", "crafting_shaped", "cobbled_deepslate"),
                recipe("hammer", "crafting_shaped", "cobbled_deepslate"));
        assertEquals(Map.of(
                "test:stonecutter", "stone|forge:stone",
                "test:mason_workbench", "brick|forge:ingots/brick",
                "test:furnace", "cobblestone|forge:cobblestone",
                "test:kiln", "deepslate|forge:stone",
                "test:machine", "deepslate|minecraft:stone_crafting_materials",
                "test:hammer", "deepslate|minecraft:stone_tool_materials"),
                findingsByRecipe(snapshot("forge", items, recipes)));
        assertEquals("sandstone|c:sandstones", findingsByRecipe(snapshot("c", items,
                List.of(recipe("machine", "crafting_shaped", "sandstone")))).get("test:machine"));
    }

    @Test
    void deepslateCanBeCorroboratedByRelatedStoneForms() {
        var deepslate = item("moon_deepslate", true);
        var cobble = item("moon_cobblestone", true, "forge:cobblestone");
        var cut = item("cut_moon_deepslate", true);
        var engraved = item("engraved_deepslate", true, "test:deepslate");
        var engravedCobble = item("engraved_cobblestone", true, "test:cobblestone");
        var snapshot = snapshot("forge", List.of(deepslate, cobble, cut, engraved, engravedCobble), List.of());
        var finding = assertSingle(UntaggedLookalikeDetector.detect(snapshot));
        assertEquals(deepslate.id(), finding.itemId());
        assertEquals("deepslate", finding.category());
        assertEquals("forge:stone", finding.suggestedTag());
    }

    @ParameterizedTest
    @CsvSource({
            "mason_table, stonecutting, stone",
            "machine, smelting, cobblestone",
            "machine, blasting, deepslate",
            "workbench, polishing, sandstone",
            "polished_workbench, crafting_shaped, sandstone",
            "stone_workbench, crafting_shaped, stone",
            "deepslate_furnace, crafting_shaped, cobbled_deepslate",
            "stone_brick_wall, crafting_shaped, cobblestone",
            "clay_bricks, crafting_shaped, brick",
            "decorative_stone_pillar, crafting_shaped, stone",
            "marble, crafting_shapeless, stone"
    })
    void preservesStoneAndBrickIdentity(String name, String type, String input) {
        var items = List.of(item("limestone", true, "forge:stone"),
                item("foo_cobblestone", true, "forge:cobblestone"),
                item("foo_sandstone", true, "forge:sandstone"),
                item("foo_deepslate", true, "c:deepslates"),
                item("cobbled_foo_deepslate", true, "minecraft:stone_crafting_materials"),
                item("clay_brick", false, "forge:ingots/brick"));
        assertTrue(HardcodedVanillaDetector.detect(snapshot("forge", items, List.of(recipe(name, type, input)))).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"blue_bed", "red_carpet", "banner", "concrete", "ivory_armchair", "black_filter"})
    void woolColorIsNeverGeneralized(String output) {
        var wool = item("woven_wool", true, "minecraft:wool");
        assertTrue(HardcodedVanillaDetector.detect(snapshot("forge", List.of(wool),
                List.of(recipe(output, "crafting_shaped", "white_wool")))).isEmpty());
    }

    @Test
    void colorIndependentWoolCraftUsesWoolTag() {
        var wool = item("woven_wool", true, "minecraft:wool");
        var plain = recipe("machine_filter", "crafting_shaped", "white_wool");
        var dyed = recipe("filter", "crafting_shaped", "white_wool", "red_dye");
        assertEquals(Map.of(plain.id(), "wool|minecraft:wool"),
                findingsByRecipe(snapshot("forge", List.of(wool), List.of(plain, dyed))));
    }

    @Test
    void materialAlternativesKeepGlassHoneyAndStorageFormsSeparate() {
        var glass = item("fused_glass", true, "forge:glass");
        var pane = item("fused_glass_pane", true, "forge:glass_panes");
        var bottle = item("wild_honey_bottle", false, "c:honeycombs");
        var comb = item("wild_honeycomb", false, "c:drinks/honey");
        var chest = item("cedar_chest", true, "forge:chests/wooden");
        var trapped = item("cedar_trapped_chest", true, "forge:chests/wooden");
        var recipes = List.of(recipe("jar_machine", "crafting_shaped", "glass"),
                recipe("filter_machine", "crafting_shaped", "glass_pane"), recipe("mead", "crafting_shapeless", "honey_bottle"),
                recipe("wax", "crafting_shapeless", "honeycomb"), recipe("storage", "crafting_shaped", "chest"),
                recipe("chest_trapped", "crafting_shaped", "chest"), recipe("trap_machine", "crafting_shaped", "trapped_chest"),
                recipe("honey_block_conversion", "crafting_shaped", "honey_bottle"));
        assertEquals(Map.of("test:jar_machine", "glass|forge:glass",
                "test:mead", "honey_bottle|forge:honey_bottles", "test:storage", "wooden_chest|forge:chests/wooden"),
                findingsByRecipe(snapshot("forge", List.of(glass, bottle, chest), recipes)));
        assertEquals(Map.of("test:filter_machine", "glass_pane|forge:glass_panes", "test:wax", "honeycomb|forge:honeycombs"),
                findingsByRecipe(snapshot("forge", List.of(pane, comb, chest, trapped), recipes)));
    }

    @ParameterizedTest
    @CsvSource({
            "leather, elk_leather, false, c:leathers, leather",
            "barrel, cedar_barrel, true, c:barrels/wooden, wooden_barrel",
            "bookshelf, cedar_bookshelf, true, c:bookshelves, bookshelf",
            "slime_ball, blue_slime_ball, false, c:slime_balls, slimeball",
            "string, linen_string, false, c:strings, string",
            "feather, goose_feather, false, c:feathers, feather",
            "bone, elk_bone, false, c:bones, bone"
    })
    void genericStapleCraftUsesItsOwnTag(String input, String alternative, boolean block, String tag, String category) {
        var snapshot = snapshot("c", List.of(item(alternative, block, tag)),
                List.of(recipe("machine", "crafting_shaped", input)));
        assertEquals(Map.of("test:machine", category + "|" + tag), findingsByRecipe(snapshot));
    }

    @Test
    void suspiciousTagMemberWithoutMetadataStillBlocksAnUnsafeRewrite() {
        var recipe = recipe("machine", "crafting_shaped", "chest");
        var tags = Map.of("forge:chests/wooden", List.of("test:cedar_chest", "test:cedar_trapped_chest"));
        var snapshot = new RegistrySnapshot("test", "test", "forge", "test", List.of(), List.of(), tags, List.of(recipe));
        assertTrue(HardcodedVanillaDetector.detect(snapshot).isEmpty());
    }

    @Test
    void recipeAlreadyAcceptingStringTagSelectorDoesNotNeedRewrite() {
        var pane = item("fused_glass_pane", true, "#c:glass_panes");
        var recipe = new RecipeInfo("test:machine", "test", "minecraft:crafting_shaped", "test:machine", 1,
                List.of(new IngredientRef("item", "minecraft:glass_pane", 1)),
                """
                {"key":{"P":["minecraft:glass_pane","#c:glass_panes"]}}
                """);
        assertTrue(HardcodedVanillaDetector.detect(snapshot("c", List.of(pane), List.of(recipe))).isEmpty());
    }

    private static <T> T assertSingle(List<T> findings) {
        assertEquals(1, findings.size(), findings::toString);
        return findings.get(0);
    }

    private static Map<String, String> findingsByRecipe(RegistrySnapshot snapshot) {
        return HardcodedVanillaDetector.detect(snapshot).stream().collect(Collectors.toMap(
                HardcodedRecipeFinding::recipeId, finding -> finding.category() + "|" + finding.suggestedTag()));
    }

    private static ItemInfo item(String name, boolean block, String... tags) {
        return new ItemInfo("test:" + name, "test", name.replace('_', ' '), false, 0, 0, block, List.of(tags));
    }

    private static RecipeInfo recipe(String name, String type, String... inputs) {
        return new RecipeInfo("test:" + name, "test", "minecraft:" + type, "test:" + name, 1,
                List.of(inputs).stream().map(input -> new IngredientRef("item", "minecraft:" + input, 1)).toList(), null);
    }

    private static RegistrySnapshot snapshot(String namespace, List<ItemInfo> items, List<RecipeInfo> recipes) {
        return new RegistrySnapshot("test", "test", namespace, "test", List.of(), items, Map.of(), recipes);
    }
}
