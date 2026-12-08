package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WoodMatrixDetectorTest {
    @ParameterizedTest
    @CsvSource({
            "bamboo, bamboo_planks, bamboo_block",
            "bamboo, bamboo_plank, stripped_bamboo_block",
            "maple, maple_plank, maple_logs",
            "maple, maple_planks, stripped_maple_log",
            "fungal, fungal_planks, fungal_stems",
            "fungal, fungal_plank, stripped_fungal_stems",
            "fungal, fungal_planks, stripped_fungal_hyphae",
            "maple, maple_planks, stripped_maple_wood"
    })
    void recognizesWoodFamiliesAndMaterialsFromEitherSibling(String family, String plank, String log) {
        var snapshot = snapshot(List.of(block("woods:" + plank, "Plank"), block("woods:" + log, "Log")), Map.of());

        assertEquals(List.of("woods:" + family), WoodMatrixDetector.detect(snapshot).woodSets()
                .stream().map(WoodMatrix.WoodSet::woodId).toList());
        var findings = UntaggedLookalikeDetector.detect(snapshot);
        assertEquals(Map.of("woods:" + plank, "plank", "woods:" + log, "log"),
                findings.stream().collect(Collectors.toMap(
                        UntaggedFinding::itemId, UntaggedFinding::category)));
    }

    @Test
    void requiresPlankTagForPrefixPlanksAndBoards() {
        var items = List.of(
                block("woods:planks_maple", "Maple Planks"),
                block("woods:maple_log", "Maple Log"),
                block("woods:pine_boards", "Pine Boards"),
                block("woods:pine_log", "Pine Log"),
                block("woods:pine_boards_log", "Pine Boards Log"));

        var untagged = snapshot(items, Map.of());
        assertEquals(List.of(), WoodMatrixDetector.detect(untagged).woodSets());
        assertEquals(List.of(), UntaggedLookalikeDetector.detect(untagged));

        var tagged = snapshot(items, Map.of("minecraft:planks", List.of("woods:planks_maple", "woods:pine_boards")));
        assertEquals(List.of("woods:maple", "woods:pine_boards"),
                WoodMatrixDetector.detect(tagged).woodSets().stream().map(WoodMatrix.WoodSet::woodId).toList());
    }

    @Test
    void distinguishesWoodFamiliesFromDecoratedPlanksAndPlankSubstitutes() {
        var result = detect(List.of(
                block("minecraft:acacia_planks", "Acacia Planks"),
                block("quark:vertical_acacia_planks", "Vertical Acacia Planks"),
                block("chipped:boxed_acacia_planks", "Boxed Acacia Planks"),
                block("regions_unexplored:black_painted_planks", "Black Painted Planks"),
                block("regions_unexplored:blue_bioshroom_planks", "Blue Bioshroom Planks"),
                block("securitycraft:reinforced_acacia_planks", "Reinforced Acacia Planks"),
                block("securitycraft:reinforced_acacia_log", "Reinforced Acacia Log"),
                block("createdieselgenerators:chip_wood_block", "Chip Wood Block"),
                block("alexsmobs:purpur_planks", "Purpur Planks"),
                block("iceandfire:dreadwood_planks", "Dreadwood Planks"),
                block("iceandfire:dreadwood_log", "Dreadwood Log"),
                block("irons_spellbooks:wisewood_planks", "Wisewood Planks"),
                block("irons_spellbooks:wisewood_bookshelf", "Wisewood Bookshelf")
        ), Map.of(
                "minecraft:planks", List.of("quark:vertical_acacia_planks", "#chipped:acacia_planks",
                        "regions_unexplored:black_painted_planks", "regions_unexplored:blue_bioshroom_planks",
                        "createdieselgenerators:chip_wood_block"),
                "chipped:acacia_planks", List.of("minecraft:acacia_planks", "chipped:boxed_acacia_planks")
        ));
        assertEquals(List.of("iceandfire:dreadwood", "irons_spellbooks:wisewood", "minecraft:acacia",
                        "regions_unexplored:blue_bioshroom"),
                result.woodSets().stream().map(WoodMatrix.WoodSet::woodId).toList());
    }

    @Test
    void requiresTwoFurnitureBlocksWithRecognizedWood() {
        var result = detect(List.of(
                block("minecraft:oak_planks", "Oak Planks"),
                block("another_furniture:oak_chair", "Oak Chair"),
                block("another_furniture:oak_bench", "Oak Bench"),
                block("alexsmobs:end_pirate_door", "End Pirate's Door"),
                block("alexsmobs:transmutation_table", "Transmutation Table"),
                block("one_off:oak_chair", "Oak Chair"),
                block("one_off:iron_chair", "Iron Chair"),
                item("one_off:oak_table_upgrade", "Oak Table Upgrade", false),
                item("sophisticatedbackpacks:chipped/loom_table_upgrade", "Chipped Loom Table Upgrade", false),
                item("sophisticatedbackpacks:chipped/mason_table_upgrade", "Chipped Mason Table Upgrade", false)
        ), Map.of());
        assertEquals(List.of("another_furniture"), result.decorMods().stream().map(WoodMatrix.DecorMod::modId).toList());
        assertEquals(Map.of("minecraft:oak", Map.of("another_furniture", 2)), result.coverage());
    }

    @Test
    void countsWoodenTrapdoorsAsWoodDecor() {
        var result = detect(List.of(
                block("minecraft:birch_planks", "Birch Planks"),
                block("minecraft:spruce_planks", "Spruce Planks"),
                block("chipped:airy_birch_trapdoor", "Airy Birch Trapdoor"),
                block("chipped:airy_spruce_trapdoor", "Airy Spruce Trapdoor")
        ), Map.of());
        assertEquals(Map.of("minecraft:birch", Map.of("chipped", 1),
                "minecraft:spruce", Map.of("chipped", 1)), result.coverage());
    }

    @Test
    void creditsEveryCompatToTheDecorModAndUsesTheExplicitWoodNamespace() {
        var items = List.of(
                block("minecraft:oak_planks", "Oak Planks"),
                block("another_furniture:oak_chair", "Oak Chair"),
                block("another_furniture:oak_table", "Oak Table"),
                block("biomesoplenty:mahogany_planks", "Mahogany Planks"),
                block("otherwoods:mahogany_planks", "Mahogany Planks"));
        var tags = Map.of("minecraft:planks",
                List.of("biomesoplenty:mahogany_planks", "otherwoods:mahogany_planks"));
        var mods = List.of(new ModInfo("another_furniture", "Another Furniture", "1"));
        assertEquals(0, detect(items, tags).coverage().get("biomesoplenty:mahogany").get("another_furniture"));

        var withCompat = new java.util.ArrayList<>(items);
        withCompat.add(block("everycomp:af/biomesoplenty/mahogany_chair", "Mahogany Chair"));
        var result = WoodMatrixDetector.detect(
                new RegistrySnapshot("1.20.1", "forge", "forge", "", mods, withCompat, tags, List.of()));
        assertEquals(List.of(new WoodMatrix.DecorMod("another_furniture", "Another Furniture")), result.decorMods());
        assertEquals(1, result.coverage().get("biomesoplenty:mahogany").get("another_furniture"));
        assertEquals(0, result.coverage().get("otherwoods:mahogany").get("another_furniture"));
    }

    @Test
    void creditsEveryCompat29MacawsFurniturePrefixToMcwFurnitures() {
        var items = List.of(
                block("biomesoplenty:mahogany_planks", "Mahogany Planks"),
                block("minecraft:oak_planks", "Oak Planks"),
                block("everycomp:mcfur/biomesoplenty/mahogany_chair", "Mahogany Chair"),
                block("everycomp:mcfur/minecraft/oak_chair", "Oak Chair"));
        var mods = List.of(new ModInfo("mcwfurnitures", "Macaw's Furniture", "1"));
        var result = WoodMatrixDetector.detect(
                new RegistrySnapshot("1.20.1", "forge", "forge", "", mods, items,
                        Map.of("minecraft:planks", List.of("biomesoplenty:mahogany_planks", "minecraft:oak_planks")),
                        List.of()));
        assertEquals(List.of(new WoodMatrix.DecorMod("mcwfurnitures", "Macaw's Furniture")), result.decorMods());
        assertEquals(1, result.coverage().get("biomesoplenty:mahogany").get("mcwfurnitures"));
    }

    @ParameterizedTest
    @CsvSource({
            "db, column, decorative_blocks", "db, beam, decorative_blocks", "db, palisade, decorative_blocks",
            "mcf, fence, mcwfences", "mcf, wall, mcwfences", "mcf, chair, mcwfurnitures",
            "mcf, desk, mcwfurnitures", "mcf, wardrobe, mcwfurnitures", "mcwfences, fence, mcwfences",
            "q, bookshelf, quark", "fd, cabinet, farmersdelight", "hc, table, handcrafted",
            "mcd, door, mcwdoors", "mcw, window, mcwwindows", "mcb, bridge, mcwbridges",
            "sd, drawers, storagedrawers", "sup, counter, supplementaries", "ap, board_window, architects_palette",
            "tw, shutters, twigs", "c, table, create", "cf, drawers, refurbished_furniture",
            "mcfur, chair, mcwfurnitures", "mcfur, desk, mcwfurnitures",
            "mct, trapdoor, mcwtrpdoors", "mcfn, fence, mcwfences",
            "custom_decor, columns, custom_decor", "unknown, beam, everycomp"
    })
    void recognizesFurnitureTokensAndResolvesModuleAliases(String module, String furniture, String target) {
        var mods = java.util.stream.Stream.of(target, "mcwfences", "mcwfurnitures").distinct()
                .map(id -> new ModInfo(id, id, "1")).toList();
        var items = List.of(
                block("minecraft:oak_planks", "Oak Planks"),
                block("minecraft:birch_planks", "Birch Planks"),
                block("everycomp:" + module + "/minecraft/oak_" + furniture, "Oak"),
                block("everycomp:" + module + "/minecraft/birch_" + furniture, "Birch"));
        var result = WoodMatrixDetector.detect(
                new RegistrySnapshot("1.20.1", "forge", "forge", "", mods, items, Map.of(), List.of()));
        assertEquals(Map.of("minecraft:oak", Map.of(target, 1),
                "minecraft:birch", Map.of(target, 1)), result.coverage());
    }

    private static WoodMatrix detect(List<ItemInfo> items, Map<String, List<String>> tags) {
        return WoodMatrixDetector.detect(snapshot(items, tags));
    }

    private static RegistrySnapshot snapshot(List<ItemInfo> items, Map<String, List<String>> tags) {
        return new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), items, tags, List.of());
    }

    private static ItemInfo block(String id, String name) {
        return item(id, name, true);
    }

    private static ItemInfo item(String id, String name, boolean block) {
        return new ItemInfo(id, id.substring(0, id.indexOf(':')), name, false, 0, 0, block, List.of());
    }
}
