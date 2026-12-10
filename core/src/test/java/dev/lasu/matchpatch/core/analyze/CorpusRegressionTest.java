package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CorpusRegressionTest {
    @Test
    void matchesCulinaryEggsWithoutCountingHatchableDragonEggs() {
        var items = List.of(
                item("hybrid_birds:guinea_fowl_egg", "Guinea Fowl Egg", false),
                item("choups_drakvyrn_mod:black_drakvyrn_egg", "Black Drakvyrn Egg", false,
                        "choups_drakvyrn_mod:drakvyrn_eggs"));
        var findings = GapAnalyzer.analyze(snapshot(items,
                List.of(recipe("bossominium:ghost_tart_rec", "bossominium:ghost_tart", "egg")))).hardcodedRecipes();
        assertEquals(1, findings.size());
        assertTrue(findings.get(0).reason().endsWith("1 modded item belongs to egg"));
    }

    @Test
    void preservesRequiredSpeciesAndStrippedWoodInNicheRecipes() {
        var items = List.of(
                item("hybrid_birds:duck", "Raw Duck", false),
                item("abyssbound:duskpine_stem", "Duskpine Stem", true, "minecraft:logs"));
        var recipes = List.of(
                recipe("hybrid_birds:turducken", "hybrid_birds:turducken", "chicken"),
                recipe("goblins_tyranny:totem_recipe", "goblins_tyranny:totem_block", "stripped_spruce_log"));
        assertEquals(List.of(), GapAnalyzer.analyze(snapshot(items, recipes)).hardcodedRecipes());

        var withStripped = List.of(item("woods:stripped_maple_log", "Stripped Maple Log", true,
                "minecraft:logs", "forge:stripped_logs"));
        var findings = GapAnalyzer.analyze(snapshot(withStripped, recipes)).hardcodedRecipes();
        assertEquals(List.of("forge:stripped_logs"),
                findings.stream().map(HardcodedRecipeFinding::suggestedTag).toList());
    }

    @Test
    void excludesHouseholdItemsAndPreparedFoodsWithIngredientNames() {
        var items = List.of(
                item("ae2:lime_covered_cable", "Lime Covered Cable", false),
                item("handcrafted:orange_sheet", "Orange Sheet", false, "handcrafted:sheets"),
                item("quark:lime_frame_empty", "Lime Item Frame", true),
                item("create:potato_cannon", "Potato Cannon", false),
                item("artifacts:onion_ring", "Onion Ring", false),
                item("create:cinder_flour", "Cinder Flour", false, "supplementaries:hourglass_dusts"),
                item("bakery:chocolate_truffle", "Chocolate Truffle", false, "forge:chocolate"),
                item("candlelight:beef_wellington", "Beef Wellington", false),
                new ItemInfo("candlelight:pork_ribs", "candlelight", "Pork Ribs", true, 6, 0.6,
                        false, List.of("forge:cooked_pork")),
                item("simplehats:apple", "Apple", false, "curios:head"),
                item("kaleidoscope_cookery:stuffed_dough_food", "Stuffed Dough", false),
                item("dtquark:glow_shroom_branch", "Glow Shroom", true, "dynamictrees:fungus_branches"),
                item("cluttered:blue_mushroom_bed", "Blue Mushroom Bed", true),
                item("biomesoplenty:potted_toadstool", "Potted Toadstool", true),
                item("farm_and_charm:strawberry_seeds", "Strawberry Seeds", false, "forge:seeds"),
                item("alexsmobs:blobfish_bucket", "Bucket of Blobfish", false),
                item("naturalist:duck_spawn_egg", "Duck Spawn Egg", false),
                item("farm_and_charm:strawberry_bag", "Bag of Strawberries", true),
                item("farmersdelight:rotten_tomato", "Rotten Tomato", false),
                item("botanicalmachinery:mechanical_daisy", "Mechanical Daisy", true)
        );
        assertEquals(List.of(), GapAnalyzer.analyze(snapshot(items, List.of())).untaggedLookalikes());
    }

    @Test
    void prioritizesSpecificProduceAndTrustedWoodTags() {
        var items = List.of(
                item("farm_and_charm:strawberry", "Strawberry", false, "forge:vegetables", "forge:strawberries"),
                item("alexsmobs:banana", "Banana", false, "forge:fruits/banana"),
                item("vinery:cherry", "Cherry", false, "forge:berries"),
                item("regions_unexplored:green_bioshroom_block", "Green Bioshroom Block", true,
                        "minecraft:wart_blocks"),
                item("regions_unexplored:green_bioshroom_planks", "Green Bioshroom Planks", true,
                        "minecraft:planks"),
                item("natures_spirit:stripped_alluaudia_bundle", "Stripped Alluaudia Bundle", true,
                        "forge:stripped_wood"),
                item("deeperdarker:echo_planks", "Echo Planks", true, "minecraft:planks"),
                item("deeperdarker:echo_log", "Echo Log", true, "deeperdarker:echo_logs"),
                item("chipped:broken_mushroom_stem", "Broken Mushroom Stem", true, "chipped:mushroom_stem"),
                item("minecraft:birch_planks", "Birch Planks", true, "minecraft:planks"),
                item("chipped:nailed_birch_planks", "Nailed Birch Planks", true, "minecraft:planks"),
                item("chipped:nailed_birch_log", "Nailed Birch Log", true, "chipped:birch_log"),
                item("chipped:wise_stripped_oak_log", "Wise Stripped Oak Log", true, "chipped:stripped_oak_log"),
                item("quark:hollow_birch_log", "Hollow Birch Log", true, "quark:hollow_logs"),
                item("alexsmobs:purpur_planks", "Purpur Planks", true),
                item("securitycraft:reinforced_birch_planks", "Reinforced Birch Planks", true),
                item("securitycraft:reinforced_birch_log", "Reinforced Birch Log", true),
                item("irons_spellbooks:translated_archevoker_log", "Translated Archevoker Log", false)
        );
        var findings = GapAnalyzer.analyze(snapshot(items, List.of())).untaggedLookalikes().stream()
                .collect(Collectors.toMap(UntaggedFinding::itemId, UntaggedFinding::suggestedTag));
        assertEquals(Map.of(
                "farm_and_charm:strawberry", "forge:berries",
                "alexsmobs:banana", "forge:fruits",
                "natures_spirit:stripped_alluaudia_bundle", "minecraft:logs",
                "deeperdarker:echo_log", "minecraft:logs"
        ), findings);
    }

    @Test
    void preservesSpeciesAndExactResourcesInSpecificRecipes() {
        var items = List.of(
                item("deeperdarker:echo_planks", "Echo Planks", true, "minecraft:planks"),
                item("deeperdarker:echo_log", "Echo Log", true, "minecraft:logs"),
                item("naturalist:catfish", "Catfish", false, "forge:raw_fishes"),
                item("naturalist:cooked_catfish", "Cooked Catfish", false, "forge:cooked_fishes"),
                item("farm_and_charm:strawberry", "Strawberry", false, "forge:berries"),
                item("farmersdelight:milk_bottle", "Milk Bottle", false, "forge:milk")
        );
        var recipes = List.of(
                recipe("mcwfurnitures:dark_oak_chair", "mcwfurnitures:dark_oak_chair", "dark_oak_log"),
                recipe("quark:building/crafting/hollowlogs/hollow_birch_log", "quark:hollow_birch_log", "birch_log"),
                recipe("quark:building/crafting/vertplanks/vertical_birch_planks", "quark:vertical_birch_planks",
                        "birch_planks"),
                recipe("farmersdelight:cutting/birch_log", "minecraft:stripped_birch_log", "birch_log"),
                recipe("handcrafted:pufferfish_trophy", "handcrafted:pufferfish_trophy", "pufferfish"),
                recipe("createdeco:green_andesite_lamp", "createdeco:green_andesite_lamp", "glow_berries"),
                recipe("kaleidoscope_cookery:pot/cod_to_cooked_cod_1", "minecraft:cooked_cod", "cod"),
                recipe("farmersdelight:milk_bottle", "farmersdelight:milk_bottle", "milk_bucket"),
                new RecipeInfo("create:haunting/glow_berries", "create", "create:haunting",
                        "minecraft:glow_berries", 1, List.of(new IngredientRef("item", "minecraft:sweet_berries", 1)), "{}"),
                new RecipeInfo("kaleidoscope_cookery:chopping_board/bone_from_cod", "kaleidoscope_cookery",
                        "kaleidoscope_cookery:chopping_board", "minecraft:bone", 3,
                        List.of(new IngredientRef("item", "minecraft:cooked_cod", 1)), "{}"),
                new RecipeInfo("travelersbackpack:ocelot", "travelersbackpack", "travelersbackpack:backpack_shaped",
                        "travelersbackpack:ocelot", 1, List.of(new IngredientRef("item", "minecraft:cod", 3)), "{}"),
                // Pixelmon infusers report every fuel as an ingredient; only items in the file are rewritable.
                new RecipeInfo("pixelmon:evo_item/syrupy_apple", "pixelmon", "pixelmon:infuser",
                        "pixelmon:syrupy_apple", 1, List.of(new IngredientRef("item", "minecraft:oak_planks", 1),
                        new IngredientRef("item", "minecraft:honey_bottle", 1)),
                        "{\"ingredients\":[{\"item\":\"minecraft:honey_bottle\"}]}"),
                // Quark computes the mixed chest's planks in code; the file names no item to rewrite.
                new RecipeInfo("quark:building/crafting/chests/mixed_chest", "quark", "quark:mixed_exclusion",
                        "minecraft:chest", 1, List.of(new IngredientRef("item", "minecraft:oak_planks", 8)),
                        "{\"type\":\"quark:mixed_exclusion\",\"subtype\":\"chest\"}"),
                recipe("mcwfurnitures:black_chaise", "mcwfurnitures:black_chaise", "oak_planks"),
                recipe("oceansdelight:fish_stew", "oceansdelight:fish_stew", "cod")
        );
        var findings = GapAnalyzer.analyze(snapshot(items, recipes)).hardcodedRecipes().stream()
                .collect(Collectors.toMap(HardcodedRecipeFinding::recipeId, HardcodedRecipeFinding::suggestedTag));
        assertEquals(Map.of("mcwfurnitures:black_chaise", "minecraft:planks",
                "oceansdelight:fish_stew", "forge:raw_fishes"), findings);
    }

    @Test
    void readsAlternativesPerSlotInBloomingOddionRecipe() {
        var eggs = List.of(item("naturalist:duck_egg", "Duck Egg", false, "forge:eggs"));
        String alternatives = """
                [{"item":"minecraft:egg"},{"tag":"forge:eggs"}]
                """.strip();
        var flexible = new RecipeInfo("biomeswevegone:blooming_oddion", "biomeswevegone", "minecraft:crafting_shaped",
                "biomeswevegone:blooming_oddion", 1,
                List.of(new IngredientRef("item", "minecraft:egg", 1), new IngredientRef("tag", "forge:eggs", 1)),
                "{\"key\":{\"E\":" + alternatives + "}}");
        var mixed = new RecipeInfo("biomeswevegone:mixed", "biomeswevegone", "minecraft:crafting_shaped",
                "biomeswevegone:blooming_oddion", 1, flexible.ingredients(),
                "{\"key\":{\"E\":" + alternatives + ",\"X\":{\"item\":\"minecraft:egg\"}}}");
        var findings = GapAnalyzer.analyze(snapshot(eggs, List.of(flexible, mixed))).hardcodedRecipes();
        assertEquals(List.of(mixed.id()), findings.stream().map(HardcodedRecipeFinding::recipeId).toList());
    }

    @Test
    void skipsRewritesThatWouldMergeTwoRecipes() {
        var items = List.of(
                item("biomesoplenty:glowshroom", "Glowshroom", true, "forge:mushrooms"),
                item("doggytalents:soy_beans", "Soy Beans", false),
                item("doggytalents:koji", "Koji", false));
        var recipes = List.of(
                shapeless("doggytalents:miso_paste", "minecraft:red_mushroom"),
                shapeless("doggytalents:natto", "minecraft:brown_mushroom"),
                recipe("farmersdelight:mushroom_rice", "farmersdelight:mushroom_rice", "red_mushroom"));
        var flagged = GapAnalyzer.analyze(snapshot(items, recipes)).hardcodedRecipes().stream()
                .map(HardcodedRecipeFinding::recipeId).collect(Collectors.toSet());
        assertEquals(Set.of("farmersdelight:mushroom_rice"), flagged);
    }

    @Test
    void keepsItemsOutOfTagsWhenTheirModGivesThemOwnRecipes() {
        var items = List.of(
                item("aether:skyroot_planks", "Skyroot Planks", true),
                item("aether:skyroot_axe", "Skyroot Axe", false),
                item("aether:skyroot_log", "Skyroot Log", true, "minecraft:logs"),
                item("biomesoplenty:fir_planks", "Fir Planks", true, "minecraft:planks"),
                item("minecraft:oak_planks", "Oak Planks", true, "minecraft:planks"),
                item("alexsmobs:emu_egg", "Emu Egg", false, "forge:eggs"),
                item("minecraft:egg", "Egg", false, "forge:eggs"),
                item("biomesoplenty:redwood_planks", "Redwood Planks", true));
        var recipes = List.of(
                axe("minecraft:wooden_axe", "tag", "minecraft:planks"),
                axe("aether:skyroot_axe", "item", "aether:skyroot_planks"),
                new RecipeInfo("additionaladditions:fried_egg", "additionaladditions", "minecraft:smelting",
                        "additionaladditions:fried_egg", 1, List.of(new IngredientRef("item", "minecraft:egg", 1)), "{}"),
                new RecipeInfo("alexsmobs:boiled_emu_egg", "alexsmobs", "minecraft:smelting",
                        "alexsmobs:boiled_emu_egg", 1, List.of(new IngredientRef("item", "alexsmobs:emu_egg", 1)), "{}"));
        var report = GapAnalyzer.analyze(snapshot(items, recipes));
        var untagged = report.untaggedLookalikes().stream().map(UntaggedFinding::itemId).collect(Collectors.toSet());
        assertFalse(untagged.contains("aether:skyroot_planks"), untagged.toString());
        var control = GapAnalyzer.analyze(snapshot(items, List.of(recipes.get(0)))).untaggedLookalikes().stream()
                .map(UntaggedFinding::itemId).collect(Collectors.toSet());
        assertTrue(control.contains("aether:skyroot_planks"), control.toString());
        assertTrue(report.hardcodedRecipes().stream().noneMatch(f -> f.recipeId().equals("additionaladditions:fried_egg")));
    }

    private static RecipeInfo axe(String id, String kind, String planks) {
        var p = new IngredientRef(kind, planks, 1);
        var stick = new IngredientRef("item", "minecraft:stick", 1);
        return new RecipeInfo(id, ItemNames.namespace(id), "minecraft:crafting_shaped", id, 1,
                List.of(p, p, p, stick, stick), "{}");
    }

    private static RecipeInfo shapeless(String id, String mushroom) {
        return new RecipeInfo(id, ItemNames.namespace(id), "minecraft:crafting_shapeless", id, 1, List.of(
                new IngredientRef("item", "doggytalents:soy_beans", 1), new IngredientRef("item", "doggytalents:koji", 1),
                new IngredientRef("item", mushroom, 1)), "{}");
    }

    @Test
    void groupsStorageBlocksAcrossModsAndSkipsGearDuplicates() {
        // NeoForge 1.21.1 niche pack: Pixelmon and Mythic Upgrades both add ruby gems, blocks and gear.
        var items = List.of(
                item("pixelmon:ruby", "Ruby", false), item("pixelmon:ruby_block", "Ruby Block", true),
                item("pixelmon:ruby_sword", "Ruby Sword", false),
                item("mythicupgrades:ruby", "Ruby", false), item("mythicupgrades:ruby_block", "Block of Ruby", true),
                item("mythicupgrades:ruby_sword", "Ruby Sword", false));
        var groups = GapAnalyzer.analyze(snapshot(items, List.of())).duplicateGroups().stream()
                .collect(Collectors.toMap(DuplicateGroup::normalizedName, DuplicateGroup::suggestedTag));
        assertEquals(Map.of("ruby", "forge:ruby", "ruby_block", "forge:storage_blocks/ruby"), groups);
    }

    @Test
    void skipsRewritesThatMakeAnotherRecipeOverlap() {
        // Forge 1.20.1 niche pack: Mekanism's raw lead block takes 8 #raw_materials/lead + 1 Mekanism raw lead, so
        // turning TFMG's 9 TFMG raw lead into 9 #raw_materials/lead would let 9 Mekanism raw lead make either block.
        var items = List.of(
                item("mekanism:raw_lead", "Raw Lead", false, "forge:raw_materials/lead"),
                item("tfmg:raw_lead", "Raw Lead", false, "forge:raw_materials/lead"),
                item("mekanism:block_raw_lead", "Block of Raw Lead", true),
                item("tfmg:raw_lead_block", "Block of Raw Lead", true));
        var tfmg = new RecipeInfo("tfmg:crafting/kinetics/raw_lead_block", "tfmg", "minecraft:crafting_shaped",
                "tfmg:raw_lead_block", 1, List.of(new IngredientRef("item", "tfmg:raw_lead", 9)),
                "{\"type\":\"minecraft:crafting_shaped\",\"key\":{\"B\":{\"item\":\"tfmg:raw_lead\"}},"
                        + "\"pattern\":[\"BBB\",\"BBB\",\"BBB\"],\"result\":{\"item\":\"tfmg:raw_lead_block\"}}");
        var mekanism = new RecipeInfo("mekanism:processing/lead/raw_storage_blocks/from_raw", "mekanism",
                "minecraft:crafting_shaped", "mekanism:block_raw_lead", 1, List.of(
                        new IngredientRef("tag", "forge:raw_materials/lead", 8),
                        new IngredientRef("item", "mekanism:raw_lead", 1)),
                "{\"type\":\"minecraft:crafting_shaped\",\"key\":{\"#\":{\"tag\":\"forge:raw_materials/lead\"},"
                        + "\"P\":{\"item\":\"mekanism:raw_lead\"}},\"pattern\":[\"###\",\"#P#\",\"###\"],"
                        + "\"result\":{\"item\":\"mekanism:block_raw_lead\"}}");
        var control = GapAnalyzer.analyze(snapshot(items, List.of(tfmg))).hardcodedRecipes().stream()
                .map(HardcodedRecipeFinding::recipeId).toList();
        assertTrue(control.contains(tfmg.id()), control.toString());
        var report = GapAnalyzer.analyze(snapshot(items, List.of(tfmg, mekanism)));
        assertTrue(report.hardcodedRecipes().stream().noneMatch(f -> f.recipeId().equals(tfmg.id())),
                report.hardcodedRecipes().toString());
    }

    private static RegistrySnapshot snapshot(List<ItemInfo> items, List<RecipeInfo> recipes) {
        return new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), items, Map.of(), recipes);
    }

    private static ItemInfo item(String id, String name, boolean block, String... tags) {
        return new ItemInfo(id, ItemNames.namespace(id), name, false, 0, 0, block, List.of(tags));
    }

    private static RecipeInfo recipe(String id, String result, String vanillaIngredient) {
        return new RecipeInfo(id, ItemNames.namespace(id), "minecraft:crafting_shapeless", result, 1,
                List.of(new IngredientRef("item", "minecraft:" + vanillaIngredient, 1)), "{}");
    }
}
