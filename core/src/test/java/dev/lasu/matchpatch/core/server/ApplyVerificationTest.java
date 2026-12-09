package dev.lasu.matchpatch.core.server;

import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApplyVerificationTest {
    @Test
    void verifiesPositionAndCountIndependentlyOfOtherUsesOfTheOriginalItem() {
        var recipe = new RecipeInfo("example:chair", "example", "minecraft:crafting_shaped", "example:chair", 3,
                List.of(new IngredientRef("item", "example:fir_planks", 1),
                        new IngredientRef("item", "minecraft:oak_planks", 1)), """
                {"pattern":["FO"],"key":{"F":{"item":"example:fir_planks"},"O":{"item":"minecraft:oak_planks"}}}
                """);
        var snapshot = new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), List.of(),
                Map.of(), List.of(recipe));
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(
                new PatchPlan.RecipeRewrite(recipe.id(), "minecraft:oak_planks", "item:example:fir_planks", null, 0),
                new PatchPlan.RecipeRewrite(recipe.id(), "minecraft:oak_planks", "item:example:fir_planks", null, 1),
                new PatchPlan.RecipeRewrite(recipe.id(), null, null, 3)), List.of());
        var result = ApplyVerification.verify(snapshot, plan);
        assertEquals(new ApplyVerification.Count(3, 2), result.recipeRewrites());
        assertEquals(List.of("Could not confirm rewrite of slot 2 in recipe example:chair"), result.unconfirmed());
    }

    @Test
    void verifiesDesiredLiveChangesAndDistinguishesFailedOrSkippedFixes() {
        var conversion = new RecipeInfo("matchpatch:conversion", "matchpatch", "minecraft:crafting_shapeless",
                "example:flour", 2, List.of(new IngredientRef("item", "minecraft:wheat", 1)), null);
        var recipe = new RecipeInfo("example:changed", "example", "example:cooking", "example:bread", 3,
                List.of(new IngredientRef("tag", "forge:flour", 1)), "{}");
        var snapshot = new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), List.of(),
                Map.of("forge:flour", List.of("example:flour", "bakery:flour"), "bakery:flours", List.of("bakery:flour")),
                List.of(recipe, conversion), List.of("example:bad"), List.of());
        var plan = new PatchPlan("1.20.1", "forge", "test",
                List.of(new PatchPlan.TagAddition("#forge:flour", List.of("#bakery:flours", "example:flour", "missing:item"))),
                List.of(new PatchPlan.RecipeRewrite(recipe.id(), "bakery:flour", "#forge:flour", 3),
                        new PatchPlan.RecipeRewrite(recipe.id(), "example:flour", "forge:flour", 9)),
                List.of(new PatchPlan.CustomConversion(conversion.id(), "minecraft:wheat", "example:flour", 2)),
                List.of("example:gone", "example:bad"));
        var result = ApplyVerification.verify(snapshot, plan);
        assertEquals(new ApplyVerification.Count(3, 2), result.tagAdditions());
        assertEquals(new ApplyVerification.Count(2, 1), result.recipeRemovals());
        assertEquals(new ApplyVerification.Count(2, 1), result.recipeRewrites());
        assertEquals(new ApplyVerification.Count(1, 1), result.conversions());
        assertEquals(3, result.unconfirmed().size());
        assertTrue(result.unconfirmed().contains("Could not confirm removal of recipe example:bad"));
    }
}
