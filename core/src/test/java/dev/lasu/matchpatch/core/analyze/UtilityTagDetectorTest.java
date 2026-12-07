package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UtilityTagDetectorTest {
    @ParameterizedTest
    @CsvSource({"1.20.1, forge, forge:tools/knives, forge:seeds", "1.21.1, c, c:tools/knife, c:seeds"})
    void detectsKnivesAndSeedsWithLoaderTags(String version, String namespace, String knives, String seeds) {
        var items = List.of(
                item("neptunium_knife", false), item("tools/flint_knife", false),
                item("tagged_knife", false, knives), item("display_knife", true),
                item("knife_crate", false), item("template_knife", false), item("sheathed_knife", false),
                item("sheath_knife", false), item("case_knife", false), item("stand_knife", false),
                item("steel_throwing_knife", false), item("quartz_cutting_knife", false, "ae2:knife"),
                new ItemInfo("aether:lightning_knife", "aether", "Lightning Knife", false, 0, 0, false, List.of()),
                item("tomato_seed", false), item("lettuce_seeds", false), item("tagged_seeds", false),
                item("seed_bag", false), item("seed_pouch", false), item("seed_oil", false), item("seed_crate", false),
                item("seed_bag_tomato_seeds", false), item("seed_pouch_turnip_seed", false),
                item("roasted_pumpkin_seeds", false), item("cooked_melon_seeds", false),
                item("toasted_sunflower_seeds", false), item("roasted_seeds", false),
                item("block_seed", true), new ItemInfo("minecraft:pumpkin_seeds", "minecraft", "", false, 0, 0, false, List.of()));
        var tags = Map.of(seeds, List.of("#garden:seed_group"), "garden:seed_group", List.of("garden:tagged_seeds"));
        var findings = detect(version, namespace, items, tags);
        assertEquals(List.of("garden:neptunium_knife", "garden:tools/flint_knife"), ids(findings, "knife"));
        assertTrue(findings.stream().filter(f -> f.category().equals("knife")).allMatch(f -> f.suggestedTag().equals(knives)));
        assertEquals(List.of("garden:lettuce_seeds", "garden:tomato_seed"), ids(findings, "seed"));
        assertTrue(findings.stream().filter(f -> f.category().equals("seed")).allMatch(f -> f.suggestedTag().equals(seeds)));
    }

    @Test
    void detectsSaplingsAndSkipsContainersPotsAndExistingMembership() {
        var items = List.of(item("maple_sapling", true), item("portable_sapling", false),
                item("potted_maple_sapling", true), item("sapling_bag", false), item("sapling_crate", true),
                item("sapling_bag_maple_sapling", false), item("sapling_crate_maple_sapling", true),
                item("peach_sapling", true, "minecraft:saplings"), item("apricot_sapling", true));
        var findings = detect("1.20.1", "forge", items, Map.of(
                "minecraft:saplings", List.of("#garden:trees"), "garden:trees", List.of("garden:apricot_sapling")));
        assertEquals(List.of("garden:maple_sapling", "garden:portable_sapling"), ids(findings, "sapling"));
        assertTrue(findings.stream().filter(f -> f.category().equals("sapling"))
                .allMatch(f -> f.suggestedTag().equals("minecraft:saplings")));
    }

    @Test
    void detectsFlowerBlocksAndSkipsDecorationsAndAllThreeVanillaFlowerTags() {
        var suffixes = List.of("flower", "blossom", "rose", "tulip", "orchid", "daisy", "lily", "poppy",
                "lavender", "hydrangea", "marigold", "violet", "clover", "daffodil", "hyacinth", "buttercup");
        var expected = new ArrayList<>(suffixes.stream().map(name -> "blue_" + name).toList());
        expected.addAll(List.of("dandelion", "lily_of_the_valley", "rose_bush", "peony"));
        var items = new ArrayList<>(expected.stream().map(name -> item(name, true)).toList());
        for (String suffix : List.of("petal", "dye", "stew", "soup", "tea", "seed", "seed_packet", "wallpaper",
                "carpet", "banner", "pot", "vase", "wreath", "garland", "brick_stairs", "plank_slab", "wood",
                "log", "leaves", "sapling", "crate", "bag")) {
            items.add(item("rose_" + suffix, true));
        }
        items.addAll(List.of(item("potted_blue_rose", true), item("paper_rose", false),
                item("tall_lavender", true, "minecraft:tall_flowers"),
                item("small_lavender", true, "minecraft:small_flowers"),
                item("tagged_lavender", true), item("track_quark_blossom", true),
                item("armchair_flower", true), item("shutter_block_poppy", true)));
        var findings = detect("1.21.1", "c", items, Map.of("minecraft:flowers", List.of("garden:tagged_lavender")));
        assertEquals(expected.stream().map(name -> "garden:" + name).sorted().toList(), ids(findings, "flower"));
        assertTrue(findings.stream().filter(f -> f.category().equals("flower"))
                .allMatch(f -> f.suggestedTag().equals("minecraft:flowers")));
    }

    @Test
    void drinkRuleRequiresAThirstModOrToughAsNailsTag() {
        var items = List.of(item("apple_juice", false));
        assertEquals(List.of(), ids(detect("1.20.1", "forge", items, Map.of(), "unrelated"), "toughasnails_drink"));
        for (String mod : List.of("toughasnails", "thirst", "thirst_was_taken")) {
            assertEquals(List.of("garden:apple_juice"),
                    ids(detect("1.20.1", "forge", items, Map.of(), mod), "toughasnails_drink"));
        }
        assertEquals(List.of("garden:apple_juice"), ids(detect("1.21.1", "c", items,
                Map.of("#toughasnails:other_tag", List.of())), "toughasnails_drink"));
        assertEquals(List.of(), ids(detect("1.21.1", "c", items,
                Map.of("toughasnails:cooling_armor", List.of("alexsmobs:froststalker_helmet")), "alexsmobs"),
                "toughasnails_drink"));
    }

    @Test
    void detectsDrinksAndSkipsContainersIngredientsAndOtherDrinkTags() {
        var names = List.of("apple_juice", "mint_tea", "pear_cider", "red_wine", "iced_coffee", "oat_latte",
                "berry_smoothie", "sparkling_lemonade", "orange_soda", "chocolate_milkshake", "ginger_ale",
                "wheat_beer", "honey_mead", "bottle_of_grape_juice");
        var items = new ArrayList<>(names.stream().map(name -> item(name, false)).toList());
        items.addAll(List.of(item("block_juice", true), item("crate_apple_juice", false), item("keg_of_cider", false),
                item("barrel_of_wine", false), item("bottle_of_dye_tea", false), item("bottle_of_ink", false),
                item("tea_leaves", false), item("bag_of_coffee", false), item("powdered_tea", false),
                item("coffee_beans", false), item("soda_powder", false), item("tea_seeds", false),
                item("dried_black_tea", false),
                new ItemInfo("garden:salmon_on_white_wine", "garden", "Salmon on white Wine Sauce", false, 0, 0, false, List.of()),
                item("strawberry_soda", false), item("tagged_beer", false, "toughasnails:drinks")));
        var findings = detect("1.21.1", "c", items, Map.of("toughasnails:hydrating_drink", List.of("#garden:sodas"),
                "garden:sodas", List.of("garden:strawberry_soda")));
        assertEquals(names.stream().map(name -> "garden:" + name).sorted().toList(), ids(findings, "toughasnails_drink"));
        assertTrue(findings.stream().filter(f -> f.category().equals("toughasnails_drink"))
                .allMatch(f -> f.suggestedTag().equals("toughasnails:drinks")));
    }

    private static List<UntaggedFinding> detect(String version, String namespace, List<ItemInfo> items,
                                                Map<String, List<String>> tags, String... mods) {
        return GapAnalyzer.analyze(new RegistrySnapshot(version, namespace.equals("forge") ? "forge" : "neoforge",
                namespace, "", List.of(mods).stream().map(id -> new ModInfo(id, id, "")).toList(),
                items, tags, List.of())).untaggedLookalikes();
    }

    private static List<String> ids(List<UntaggedFinding> findings, String category) {
        return findings.stream().filter(f -> f.category().equals(category)).map(UntaggedFinding::itemId).toList();
    }

    private static ItemInfo item(String name, boolean block, String... tags) {
        return new ItemInfo("garden:" + name, "garden", name, false, 0, 0, block, List.of(tags));
    }
}
