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
    private static final IngredientRef COD = new IngredientRef("item", "minecraft:cod", 1);
    private static final IngredientRef EGG = new IngredientRef("item", "minecraft:egg", 1);

    @Test
    void conversionsRequireExactlyOneInputEvenWhenDuplicateCountsAreAggregated() {
        var conversion = new PatchPlan.CustomConversion("example:stew", "minecraft:cod", "example:soup", 1);
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(), List.of(conversion));
        for (var inputs : List.of(List.of(COD, EGG), List.of(COD, COD),
                List.of(new IngredientRef("item", "minecraft:cod", 2)), List.of(new IngredientRef("tag", "minecraft:cod", 1)))) {
            var result = ApplyVerification.verify(snapshot(shapeless(null, inputs)), plan);
            assertEquals(new ApplyVerification.Count(1, 0), result.conversions());
            assertEquals(List.of("Could not confirm conversion example:stew"), result.failures());
        }
    }

    @Test
    void distinguishesAlternativesFromSeparateIngredientsAndIgnoresShapelessOrder() {
        var original = shapeless("[{\"item\":\"cod\"}]", List.of(COD));
        var rewrite = new PatchPlan.RecipeRewrite(original.id(), "", "item:minecraft:egg", null, 8);
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(rewrite), List.of());
        var originals = Map.of(original.id(), original);
        var inputs = "[{\"item\":\"egg\"},{\"item\":\"cod\"}]";
        var reversed = shapeless(inputs, List.of(EGG, COD));
        var alternatives = shapeless("[" + inputs + "]", List.of(EGG, COD));
        assertEquals(1, ApplyVerification.verify(snapshot(reversed), plan, originals, "datapack").recipeRewrites().confirmed());
        assertEquals(0, ApplyVerification.verify(snapshot(alternatives), plan, originals, "datapack").recipeRewrites().confirmed());
        assertEquals(0, ApplyVerification.verify(snapshot(original), plan).recipeRewrites().confirmed());
    }

    @Test
    void checksSlotOverridesAndRecipeWideChangesTogetherAcrossLoaderFormats() {
        var original = shapeless("""
                [{"item":"cod"},{"item":"cod"}]
                """, List.of(COD, COD));
        var tag = new IngredientRef("tag", "test:fish", 1);
        var edits = List.of(new PatchPlan.RecipeRewrite(original.id(), "minecraft:cod", "#test:fish", null),
                new PatchPlan.RecipeRewrite(original.id(), "minecraft:cod", "item:minecraft:egg", null, 0));
        var originals = Map.of(original.id(), original);
        var inputs = """
                [{"item":"egg"},{"tag":"test:fish"}]
                """;
        var changed = shapeless(inputs, List.of(EGG, tag));
        var stale = shapeless(inputs, List.of(EGG, COD));
        var wrongOutput = new RecipeInfo(changed.id(), changed.modId(), changed.type(), changed.resultItem(), 2,
                changed.ingredients(), changed.rawJson());
        for (String format : List.of("datapack", "kubejs")) {
            for (String version : List.of("1.20.1", "1.21.1")) {
                var plan = new PatchPlan(version, "fabric", "test", List.of(), edits, List.of());
                for (RecipeInfo recipe : List.of(changed, stale, wrongOutput)) {
                    var snapshot = new RegistrySnapshot(version, "fabric", "c", "", List.of(), List.of(),
                            Map.of(), List.of(recipe));
                    var result = ApplyVerification.verify(snapshot, plan, originals, format);
                    assertEquals(recipe == changed ? 2 : 0, result.recipeRewrites().confirmed());
                }
            }
        }
    }

    @Test
    void supportsModdedIngredientListAppends() {
        var original = new RecipeInfo("example:stew", "example", "example:mixer", "example:soup", 1, List.of(COD), """
                {"ingredients":[{"item":"cod"}]}
                """);
        var appended = new RecipeInfo(original.id(), original.modId(), original.type(), original.resultItem(), 1,
                List.of(COD, EGG), """
                {"ingredients":[{"item":"cod"},{"item":"egg"}]}
                """);
        var rewrite = new PatchPlan.RecipeRewrite(original.id(), "", "item:minecraft:egg", null, 8);
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(rewrite), List.of());
        var originals = Map.of(original.id(), original);
        assertEquals(1, ApplyVerification.verify(snapshot(appended), plan, originals, "datapack").recipeRewrites().confirmed());
        assertEquals(0, ApplyVerification.verify(snapshot(original), plan, originals, "datapack").recipeRewrites().confirmed());
    }

    @Test
    void scriptedKubeJsReplacementsUseTheLiveCountsDespiteUnchangedSourceJson() {
        var inputs = "[{\"item\":\"cod\"},{\"item\":\"cod\"}]";
        var original = shapeless(inputs, List.of(COD, COD));
        var rewrite = new PatchPlan.RecipeRewrite(original.id(), "minecraft:cod", "item:minecraft:egg", null);
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(rewrite), List.of());
        var originals = Map.of(original.id(), original);
        var changed = snapshot(shapeless(inputs, List.of(EGG, EGG)));
        var partial = snapshot(shapeless(inputs, List.of(EGG)));
        assertEquals(1, ApplyVerification.verify(changed, plan, originals, "kubejs").recipeRewrites().confirmed());
        assertEquals(0, ApplyVerification.verify(partial, plan, originals, "kubejs").recipeRewrites().confirmed());
        assertEquals(0, ApplyVerification.verify(changed, plan, originals, "datapack").recipeRewrites().confirmed());
    }

    private static RecipeInfo shapeless(String inputs, List<IngredientRef> ingredients) {
        return new RecipeInfo("example:stew", "example", "minecraft:crafting_shapeless", "example:soup", 1,
                ingredients, inputs == null ? null : "{\"ingredients\":" + inputs + "}");
    }

    private static RegistrySnapshot snapshot(RecipeInfo recipe) {
        return new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), List.of(), Map.of(), List.of(recipe));
    }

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
