package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BrokenTagDetectorTest {
    @Test
    void bridgesRenamesAndSamePathTagsViaResolvedMembers() {
        var findings = detect("c", Map.of(
                "c:foods/raw_fish", List.of("#minecraft:fishes"), "minecraft:fishes", List.of("minecraft:cod"),
                "c:buckets/milk", List.of("minecraft:milk_bucket"),
                "c:ingots/steel", List.of("a:steel_ingot", "b:steel_ingot"),
                "c:glass_blocks", List.of("minecraft:glass"),
                "forge:valid", List.of("a:item")),
                recipe("a:soup", "forge:raw_fishes", "forge:milk", "forge:ingots/steel", "forge:glass", "forge:valid"));

        assertEquals(4, findings.size());
        assertEquals("#c:foods/raw_fish", findings.get("forge:raw_fishes").suggestedBridgeTag());
        assertEquals("#c:buckets/milk", findings.get("forge:milk").suggestedBridgeTag());
        assertEquals("#c:glass_blocks", findings.get("forge:glass").suggestedBridgeTag());
        assertEquals("#c:ingots/steel", findings.get("forge:ingots/steel").suggestedBridgeTag());
        assertEquals(2, findings.get("forge:ingots/steel").bridgeMemberCount());
        assertEquals("split_namespace", findings.get("forge:ingots/steel").issueKind());
    }

    @Test
    void reversesMappingsAndSkipsBridgesThatWouldAddNoMembersOrCreateCycles() {
        var findings = detect("forge", Map.of(
                "forge:cobblestone", List.of("minecraft:cobblestone"),
                "forge:dusts/iron", List.of("#c:dusts/iron", "a:iron_dust"),
                "c:gems/ruby", List.of("a:ruby"), "forge:gems/ruby", List.of("a:ruby"),
                "forge:stone", List.of("minecraft:stone")),
                recipe("a:x", "c:cobblestones", "c:dusts/iron", "c:gems/ruby", "c:deepslates"));
        assertEquals("#forge:cobblestone", findings.get("c:cobblestones").suggestedBridgeTag());
        assertEquals("empty_tag", findings.get("c:dusts/iron").issueKind());
        assertEquals("empty_tag", findings.get("c:deepslates").issueKind());
        assertEquals(3, findings.size());
    }

    @Test
    void countsRecipesOnceAndLimitsSortedSamplesForMissingAndDefinedEmptyTags() {
        var recipes = IntStream.rangeClosed(1, 7).mapToObj(i ->
                recipe("a:r" + (8 - i), "#forge:empty", "forge:empty", "missing")).toArray(RecipeInfo[]::new);
        var findings = detect("forge", Map.of("forge:empty", List.of("#forge:also_empty")), recipes);
        assertEquals(2, findings.size());
        var empty = findings.get("forge:empty");
        assertEquals(7, empty.recipeCount());
        assertEquals(List.of("a:r1", "a:r2", "a:r3", "a:r4", "a:r5"), empty.sampleRecipes());
        assertEquals("empty_tag", empty.issueKind());
        assertEquals(0, empty.bridgeMemberCount());
        assertNull(empty.suggestedBridgeTag());
        assertEquals("empty_tag", findings.get("minecraft:missing").issueKind());
    }

    @Test
    void bridgesCornDelightMeatTagsToTheirMatchingNeoForgeCategories() {
        var findings = detect("c", Map.of(
                "c:foods/cooked_beef", List.of("minecraft:cooked_beef", "farmersdelight:beef_patty"),
                "c:foods/raw_chicken", List.of("minecraft:chicken", "farmersdelight:chicken_cuts"),
                "c:foods/raw_meat", List.of("minecraft:porkchop")),
                recipe("corn_delight:cooking/classic_corn_dog", "forge:cooked_beef"),
                recipe("corn_delight:cooking/corn_soup", "forge:raw_chicken", "forge:raw_pork"));

        assertEquals("#c:foods/cooked_beef", findings.get("forge:cooked_beef").suggestedBridgeTag());
        assertEquals("#c:foods/raw_chicken", findings.get("forge:raw_chicken").suggestedBridgeTag());
        assertEquals("empty_tag", findings.get("forge:raw_pork").issueKind());
    }

    private static Map<String, BrokenTagFinding> detect(String namespace, Map<String, List<String>> tags,
                                                       RecipeInfo... recipes) {
        var snapshot = new RegistrySnapshot("1.20.1", "forge", namespace, "",
                List.of(), List.of(), tags, List.of(recipes));
        var report = GapAnalyzer.analyze(snapshot);
        assertEquals(report.brokenTags().size(), report.summary().brokenTagCount());
        return report.brokenTags().stream().collect(Collectors.toMap(BrokenTagFinding::tag, finding -> finding));
    }

    private static RecipeInfo recipe(String id, String... tags) {
        var refs = List.of(tags).stream().map(tag -> new IngredientRef("tag", tag, 1)).toList();
        return new RecipeInfo(id, "a", "a:custom", "a:soup", 1, refs, null);
    }
}
