package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DuplicateNameDetectorTest {
    @Test
    void ignoresAmbiguousNamesAndItemsTiedToDifferentEntitiesOrHosts() {
        assertEquals(List.of(), detect(List.of(
                item("meadow:frame", "Frame", true),
                item("securitycraft:keypad_frame", "Frame", true),
                item("biomesoplenty:liquid_null_bucket", "Bucket", false),
                item("simplehats:bucket", "Bucket", false),
                item("createaddition:straw", "Straw", false),
                item("farmersdelight:straw", "Straw", false),
                item("quark:crab_spawn_egg", "Crab Spawn Egg", false),
                item("naturalist:crab_spawn_egg", "Crab Spawn Egg", false),
                item("sophisticatedbackpacks:anvil_upgrade", "Anvil Upgrade", false),
                item("travelersbackpack:anvil_upgrade", "Anvil Upgrade", false),
                item("alexsmobs:banner_pattern_bear", "Banner Pattern", false),
                item("supplementaries:dragon_banner_pattern", "Banner Pattern", false),
                item("bakery:pancake", "Pancake", false),
                item("supplementaries:pancake_disc", "Pancake", false),
                item("supplementaries:pancake", "Pancake", true, "minecraft:music_discs")
        )));
    }

    @Test
    void keepsEquivalentMaterialsAndFurnitureWithoutMergingUnrelatedBlocksAndItems() {
        var groups = detect(List.of(
                item("irons_spellbooks:claymore", "Claymore", false),
                item("securitycraft:claymore", "Claymore", true),
                item("ad_astra:iron_rod", "Iron Rod", false),
                item("createaddition:iron_rod", "Iron Rod", false),
                item("quark:iron_rod", "Iron Rod", true),
                item("another_furniture:acacia_bench", "Acacia Bench", true),
                item("handcrafted:acacia_bench", "Acacia Bench", true)
        ));
        assertEquals(List.of("acacia_bench", "iron_rod"), groups.stream().map(DuplicateGroup::normalizedName).toList());
        assertEquals(List.of("ad_astra:iron_rod", "createaddition:iron_rod"),
                groups.get(1).items().stream().map(DuplicateGroup.Item::id).toList());
    }

    @Test
    void broadCropTagsAndGameplayTagsDoNotStandInForSpecificIngredientTags() {
        var groups = detect(List.of(
                item("farm_and_charm:lettuce", "Lettuce", false, "farm_and_charm:crops", "forge:vegetables"),
                item("kaleidoscope_cookery:lettuce", "Lettuce", false, "farm_and_charm:crops", "forge:vegetables",
                        "forge:crops/lettuce"),
                item("farm_and_charm:onion", "Onion", false, "forge:crops/onion"),
                item("farmersdelight:onion", "Onion", false, "forge:crops/onion"),
                item("biomesoplenty:lavender", "Lavender", true, "ad_astra:destroyed_in_space"),
                item("natures_spirit:lavender", "Lavender", true, "ad_astra:destroyed_in_space"),
                item("ad_astra:glacian_leaves", "Glacian Leaves", true, "ad_astra:destroyed_in_space")
        ));
        assertEquals(List.of("lavender", "lettuce"), groups.stream().map(DuplicateGroup::normalizedName).toList());
        assertEquals("forge:crops/lettuce", groups.get(1).suggestedTag());
    }

    @Test
    void localizedDisplayNamesDoNotChangeGroupIdentityOrTag() {
        var groups = detect(List.of(item("create:wheat_flour", "Пшеничная мука", false),
                item("bakery:flour", "小麦粉", false), item("example:flour_from_wheat", "小麦の粉", false)));
        assertEquals(1, groups.size());
        assertEquals("flour", groups.get(0).normalizedName());
        assertEquals("forge:flour", groups.get(0).suggestedTag());
        assertEquals(3, groups.get(0).items().size());
    }

    @Test
    void hardcodedModdedDuplicateGetsRewriteToTheUnifyingTag() {
        var recipe = new RecipeInfo("bakery:bread", "bakery", "example:milling", "bakery:bread", 1,
                List.of(new IngredientRef("item", "create:wheat_flour", 1)),
                "{\"input\":\"create:wheat_flour\",\"output\":\"bakery:bread\"}");
        var snapshot = new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(),
                List.of(item("create:wheat_flour", "小麦粉", false), item("bakery:flour", "Мука", false)),
                Map.of(), List.of(recipe));
        var audit = GapAnalyzer.analyze(snapshot);
        var finding = audit.hardcodedRecipes().get(0);
        assertEquals(recipe.id(), finding.recipeId());
        assertEquals("create:wheat_flour", finding.hardcodedItem());
        assertEquals(audit.duplicateGroups().get(0).suggestedTag(), finding.suggestedTag());
        assertEquals(audit.duplicateGroups().get(0).id(), finding.duplicateGroupId());
    }

    private static List<DuplicateGroup> detect(List<ItemInfo> items) {
        return DuplicateNameDetector.detect(new RegistrySnapshot("1.20.1", "forge", "forge", "",
                List.of(), items, Map.of(), List.of()));
    }

    private static ItemInfo item(String id, String name, boolean block, String... tags) {
        return new ItemInfo(id, ItemNames.namespace(id), name, false, 0, 0, block, List.of(tags));
    }
}
