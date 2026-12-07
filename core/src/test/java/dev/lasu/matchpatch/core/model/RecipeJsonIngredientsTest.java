package dev.lasu.matchpatch.core.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class RecipeJsonIngredientsTest {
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
    void prefersLiveIngredientsAndAcceptsMissingJson() {
        var live = List.of(new IngredientRef("item", "minecraft:cod", 1));
        assertSame(live, RecipeJsonIngredients.fallback(live, "{}"));
        assertEquals(List.of(), RecipeJsonIngredients.fallback(List.of(), null));
    }
}
