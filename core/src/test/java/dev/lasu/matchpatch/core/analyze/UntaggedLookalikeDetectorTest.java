package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UntaggedLookalikeDetectorTest {
    @Test
    void skipsOriginsDietFindingsWhenOriginsIsAbsent() {
        var items = List.of(food("foods:raw_venison", "Raw Venison"),
                food("foods:fillet", "Fillet", "c:foods/raw_fish"));
        var findings = detect(List.of(), items, Map.of());

        assertTrue(originsMeat(findings).isEmpty());
        assertTrue(findings.stream().anyMatch(finding -> finding.suggestedTag().equals("forge:raw_meat")));
    }

    @Test
    void recognizesOriginsFromEachSupportedModIdOrAnOriginsTagKey() {
        var items = List.of(food("foods:raw_venison", "Raw Venison"));
        for (String modId : List.of("origins", "origins_forge", "apoli")) {
            assertEquals(1, originsMeat(detect(List.of(modId), items, Map.of())).size(), modId);
        }
        assertEquals(1, originsMeat(detect(List.of(), items, Map.of("origins:unrelated", List.of()))).size());
    }

    @Test
    void compatibilityTagDoesNotSignalOriginsWhenModListIsAvailable() {
        var items = List.of(food("blue_skies:venison", "Venison"),
                food("alexsmobs:blobfish", "Blobfish"));
        var tags = Map.of("origins:meat", List.of("alexsmobs:blobfish"));
        assertTrue(originsMeat(detect(List.of("alexsmobs", "blue_skies"), items, tags)).isEmpty());
        assertEquals(1, originsMeat(detect(List.of("origins", "alexsmobs", "blue_skies"), items, tags)).size());
    }

    @Test
    void doesNotSuggestRawIngredientTagsForPreparedMeals() {
        var items = List.of(food("crabbersdelight:fish_stick", "Fish Stick"),
                food("farmersdelight:cod_roll", "Cod Roll"),
                food("farmersdelight:grilled_salmon", "Grilled Salmon", "farmersdelight:meals"),
                food("mynethersdelight:sausage_and_potatoes", "Sausage and Potatoes"),
                food("ubesdelight:chicken_inasal", "Chicken Inasal"),
                food("ubesdelight:chicken_inasal_rice", "Chicken Inasal Rice"));
        assertTrue(detect(List.of("crabbersdelight"), items, Map.of()).isEmpty());
    }

    @Test
    void reusesTheNeoForgeMilkTagSharedByVanillaAndFarmersDelight() {
        var milk = food("farmersdelight:milk_bottle", "Milk Bottle");
        var recipe = new RecipeInfo("exotic_food:butter_recipe", "exotic_food", "minecraft:crafting_shapeless",
                "exotic_food:butter", 3, List.of(new IngredientRef("item", "minecraft:milk_bucket", 2)), null);
        var tags = Map.of("c:foods/milk", List.of("minecraft:milk_bucket", milk.id()),
                "c:buckets/milk", List.of("minecraft:milk_bucket"));
        var snapshot = new RegistrySnapshot("1.21.1", "neoforge", "c", "",
                List.of(), List.of(milk), tags, List.of(recipe));

        var audit = GapAnalyzer.analyze(snapshot);
        assertTrue(audit.untaggedLookalikes().isEmpty());
        assertEquals(List.of("c:foods/milk"), audit.hardcodedRecipes().stream()
                .map(HardcodedRecipeFinding::suggestedTag).toList());
    }

    @Test
    void suggestsOriginsMeatForEdibleRawAndCookedMeatAndFish() {
        var items = List.of(food("foods:raw_venison", "Raw Venison"),
                food("foods:cooked_boar", "Cooked Boar"),
                food("foods:steak", "Steak"),
                food("foods:raw_trout", "Raw Trout"),
                food("foods:grilled_trout", "Grilled Trout"),
                food("foods:cutlets", "Cutlets", "forge:raw_meat"),
                food("foods:roast", "Roast", "c:foods/cooked_meat"),
                food("foods:fillet", "Fillet", "c:foods/cooked_fish"));
        var findings = originsMeat(detect(List.of("origins"), items, Map.of()));

        assertEquals(items.stream().map(ItemInfo::id).sorted().toList(),
                findings.stream().map(UntaggedFinding::itemId).toList());
        for (UntaggedFinding finding : findings) {
            String reason = finding.reason().toLowerCase(Locale.ROOT);
            assertEquals("origins_meat", finding.category());
            assertTrue(finding.isFood(), finding.itemId());
            assertTrue(finding.confidence() >= 0.8 && finding.confidence() <= 1, finding.itemId());
            assertTrue(reason.contains("origins") && reason.contains("carnivore") && reason.contains("vegetarian"),
                    finding.reason());
        }
    }

    @Test
    void skipsExistingDietMembershipAndFoodsWithoutAnimalMeat() {
        var items = List.of(
                food("foods:raw_venison", "Raw Venison", "origins:meat"),
                food("foods:raw_duck", "Raw Duck", "origins:ignore_diet"),
                food("foods:raw_boar", "Raw Boar"),
                food("foods:raw_turkey", "Raw Turkey"),
                food("foods:mock_chicken", "Mock Chicken", "forge:raw_meat"),
                food("foods:vegetarian_bacon", "Vegetarian Bacon"),
                food("foods:soy_meat", "Soy Meat"),
                food("foods:steak", "Steak", "c:foods/cooked_meat", "c:foods/plant_based"),
                food("foods:cauliflower_steak", "Cauliflower Steak"),
                food("foods:eggplant", "Eggplant"),
                food("minecraft:beef", "Raw Beef"),
                new ItemInfo("foods:raw_bear", "foods", "Raw Bear", false, 0, 0, false,
                        List.of("forge:raw_meat")));
        var tags = Map.of(
                "origins:meat", List.of("#foods:meats"),
                "origins:ignore_diet", List.of("#foods:diet_exceptions"),
                "foods:meats", List.of("foods:raw_boar"),
                "foods:diet_exceptions", List.of("foods:raw_turkey"));

        assertEquals(List.of(), originsMeat(detect(List.of("origins"), items, tags)));
    }

    private static List<UntaggedFinding> originsMeat(List<UntaggedFinding> findings) {
        return findings.stream().filter(finding -> finding.suggestedTag().equals("origins:meat")).toList();
    }

    private static List<UntaggedFinding> detect(List<String> modIds, List<ItemInfo> items,
            Map<String, List<String>> tags) {
        var mods = modIds.stream().map(id -> new ModInfo(id, id, "")).toList();
        return UntaggedLookalikeDetector.detect(new RegistrySnapshot("1.20.1", "forge", "forge", "",
                mods, items, tags, List.of()));
    }

    private static ItemInfo food(String id, String name, String... tags) {
        return new ItemInfo(id, id.substring(0, id.indexOf(':')), name, true, 4, 0.3, false, List.of(tags));
    }
}
