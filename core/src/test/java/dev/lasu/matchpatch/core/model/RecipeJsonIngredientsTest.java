package dev.lasu.matchpatch.core.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class RecipeJsonIngredientsTest {
    @Test
    void fluidAndChemicalTagsDoNotBecomeItemTags() {
        assertEquals(List.of(new IngredientRef("tag", "c:milk", 1)),
                RecipeJsonIngredients.fallback(List.of(), """
                        {"ingredients":[{"tag":"c:milk"},{"tag":"c:milk","amount":250,"type":"neoforge:tag"},
                          {"fluidTag":"forge:milk","amount":250},{"tag":"c:water","amount":500},
                          {"fluid":"minecraft:water","amount":250},{"tag":"mekanism:water_vapor","amount":1}]}
                        """));
    }

    @Test
    void recognizesNestedMachineItemFieldsWithoutPromotingMetadata() {
        assertEquals(List.of(new IngredientRef("item", "minecraft:carrot", 1)),
                RecipeJsonIngredients.fallback(List.of(), """
                        {"type":"mekanism:painting","itemInput":{"ingredient":{"item":"minecraft:carrot"}},
                         "chemicalInput":{"amount":1,"tag":"mekanism:red"},"output":{"item":"minecraft:potato"}}
                        """));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ingredient", "ingredients", "input", "inputs"})
    void findsMachineInputsWithoutReadingOutputsOrFluids(String field) {
        var ingredients = RecipeJsonIngredients.fallback(List.of(), """
                {"%s":[["cod","#forge:fish"],{"item":"create:wheat_flour","count":3},{"fluid":"minecraft:water"}],
                 "output":{"item":"minecraft:salmon"}}
                """.formatted(field));
        assertEquals(List.of(new IngredientRef("item", "minecraft:cod", 1),
                new IngredientRef("tag", "forge:fish", 1), new IngredientRef("item", "create:wheat_flour", 3)), ingredients);
    }

    @Test
    void prefersLiveIngredientsAndAcceptsMissingOrMalformedJson() {
        var live = List.of(new IngredientRef("item", "minecraft:cod", 1));
        assertSame(live, RecipeJsonIngredients.fallback(live, "{}"));
        assertSame(live, RecipeJsonIngredients.fallback(live, """
                {"type":"mekanism:crushing","input":{"amount":2,
                """));
        assertEquals(List.of(), RecipeJsonIngredients.fallback(List.of(), null));
        assertEquals(List.of(), RecipeJsonIngredients.fallback(List.of(), "{not json"));
    }

    @Test
    void preservesShapedSlotCountsAndReads26_2StringSelectors() {
        var furnace = RecipeJsonIngredients.fallback(List.of(), """
                {"type":"minecraft:crafting_shaped",
                 "pattern":["###","# #","###"],
                 "key":{"#":"#c:cobblestones"},
                 "result":{"id":"minecraft:furnace","count":1}}
                """);
        assertEquals(8, furnace.size());
        assertEquals(new IngredientRef("tag", "c:cobblestones", 1), furnace.get(0));

        var shapedMixed = RecipeJsonIngredients.fallback(List.of(), """
                {"type":"minecraft:crafting_shaped",
                 "pattern":["AB"," A"],
                 "key":{"A":"oak_planks","B":["minecraft:stick","#c:rods/wooden"]},
                 "result":{"id":"example:frame","count":1}}
                """);
        assertEquals(List.of(
                new IngredientRef("item", "minecraft:oak_planks", 1),
                new IngredientRef("item", "minecraft:stick", 1),
                new IngredientRef("tag", "c:rods/wooden", 1),
                new IngredientRef("item", "minecraft:oak_planks", 1)), shapedMixed);
    }

    @Test
    void readsSmithingAndTransmuteInputFields() {
        var smithing = RecipeJsonIngredients.fallback(List.of(), """
                {"type":"minecraft:smithing_transform",
                 "template":"minecraft:netherite_upgrade_smithing_template",
                 "base":"minecraft:diamond_sword",
                 "addition":"#minecraft:netherite_tool_materials",
                 "result":{"id":"minecraft:netherite_sword"}}
                """);
        assertEquals(List.of(
                new IngredientRef("item", "minecraft:netherite_upgrade_smithing_template", 1),
                new IngredientRef("item", "minecraft:diamond_sword", 1),
                new IngredientRef("tag", "minecraft:netherite_tool_materials", 1)), smithing);

        var transmute = RecipeJsonIngredients.fallback(List.of(), """
                {"type":"minecraft:crafting_transmute",
                 "input":"#minecraft:shulker_boxes",
                 "material":"minecraft:red_dye",
                 "result":{"id":"minecraft:red_shulker_box"}}
                """);
        assertEquals(List.of(
                new IngredientRef("tag", "minecraft:shulker_boxes", 1),
                new IngredientRef("item", "minecraft:red_dye", 1)), transmute);
    }
}
