package dev.lasu.matchpatch.core.analyze;

import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.FluidCatalog;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeJsonIngredients;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ProcessingCollisionTest {
    private static final String TEA = """
            {"type":"create:mixing","heatRequirement":"heated",
             "ingredients":[{"item":"pack:leaf"},{"fluid":"minecraft:water","amount":250}],
             "results":[{"fluid":"create:tea","amount":500}]}
            """;
    private static final String MILK = """
            {"type":"create:mixing","heatRequirement":"heated",
             "ingredients":[{"fluidTag":"c:water","amount":250},{"tag":"pack:leaves"}],
             "results":[{"fluid":"pack:milk","amount":300}]}
            """;
    private static final FluidCatalog FLUIDS = new FluidCatalog(
            Map.of("minecraft:water", "minecraft:water_bucket", "minecraft:lava", "minecraft:lava_bucket",
                    "create:tea", "minecraft:air", "pack:milk", "minecraft:milk_bucket"),
            Map.of("c:water", List.of("minecraft:water"), "pack:mixed", List.of("minecraft:lava", "minecraft:water")));

    @Test
    void resolvesBothKindsOfTagAndShowsDistinctFluidOnlyResults() {
        var matches = RecipeCollisionDetector.detect(pair("forge", TEA, MILK));
        assertEquals(1, matches.size());
        var clash = matches.get(0);
        assertEquals("create:mixing", clash.recipeType());
        assertEquals("250 mB minecraft:water + pack:leaf", clash.conflictingInput());
        assertEquals("500 mB create:tea", clash.resultA());
        assertEquals("300 mB pack:milk", clash.resultB());
        assertTrue(clash.reason().contains("heat"));
        assertTrue(RecipeCollisionDetector.detect(pair("fabric", TEA, MILK)).get(0)
                .conflictingInput().contains("250 droplets"));
    }

    @Test
    void warnsBeforeAnEditIntroducesAFluidOverlap() {
        var source = pair("forge", TEA.replace("minecraft:water", "minecraft:lava"), MILK);
        assertTrue(RecipeCollisionDetector.detect(source).isEmpty());
        var edit = new PatchPlan.FluidEdit(1, false, "minecraft:lava", 250, "#pack:mixed", 250);
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(),
                List.of(new PatchPlan.RecipeRewrite("a:tea", edit)), List.of());
        assertEquals(1, PlanCollisionChecker.check(source, plan).size());
    }

    @Test
    void avoidsUnprovenOverlapsAndKeepsItemsDistinctFromFluids() {
        for (String other : List.of(
                MILK.replace("250", "100"), MILK.replace("heated", "superheated"),
                MILK.replace("create:mixing", "create:compacting"), MILK.replace("c:water", "c:missing"),
                MILK.replace("pack:milk", "create:tea").replace("300", "500"),
                MILK.replace("\"amount\":250", "\"amount\":250,\"nbt\":{\"limit\":1}"),
                MILK.replace("\"amount\":300", "\"amount\":300,\"chance\":0.1"),
                MILK.replace("\"tag\":\"pack:leaves\"", "\"item\":\"pack:leaf\",\"damage\":1"),
                MILK.replace("\"fluidTag\":\"c:water\",\"amount\":250", "\"item\":\"minecraft:water\""),
                MILK.replace("\"type\":", "\"conditions\":[{\"type\":\"forge:false\"}],\"type\":"))) {
            assertTrue(RecipeCollisionDetector.detect(pair("forge", TEA, other)).isEmpty(), other);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"create:mixing", "create:filling", "create:compacting"})
    void handlesModernInputTagsAndItemOutputs(String type) {
        String a = """
                {"type":"%s","ingredients":[{"item":"pack:vial"},{"type":"neoforge:single","fluid":"minecraft:water","amount":50}],
                 "results":[{"id":"pack:drink"}]}
                """.formatted(type);
        String b = a.replace("neoforge:single", "neoforge:tag").replace("\"fluid\":\"minecraft:water\"", "\"tag\":\"c:water\"")
                .replace("pack:drink", "pack:juice");
        var clashes = RecipeCollisionDetector.detect(pair("neoforge", a, b));
        assertEquals(1, clashes.size());
        assertEquals("pack:drink", clashes.get(0).resultA());
        assertEquals("pack:juice", clashes.get(0).resultB());
    }

    @Test
    void detectsDifferentByproductsEvenWhenTheBottleIsIdentical() {
        String a = """
                {"type":"create:emptying","ingredients":[{"item":"pack:drink"}],
                 "results":[{"id":"minecraft:glass_bottle"},{"id":"create:tea","amount":250}]}
                """;
        String b = a.replace("create:tea", "pack:milk");
        var clashes = RecipeCollisionDetector.detect(pair("neoforge", a, b));
        assertEquals(1, clashes.size());
        assertTrue(clashes.get(0).resultB().contains("250 mB pack:milk"));
        assertTrue(clashes.get(0).resultB().contains("minecraft:glass_bottle"));
    }

    private static RegistrySnapshot pair(String loader, String a, String b) {
        return new RegistrySnapshot("neoforge".equals(loader) ? "1.21.1" : "1.20.1", loader, "c", "",
                List.of(), List.of(), Map.of("pack:leaves", List.of("pack:leaf")),
                List.of(recipe("a:tea", a), recipe("b:milk", b)), List.of(), List.of(), Map.of(), Map.of(), FLUIDS);
    }

    private static RecipeInfo recipe(String id, String json) {
        var source = JsonParser.parseString(json).getAsJsonObject();
        return new RecipeInfo(id, id.substring(0, 1), source.get("type").getAsString(), "minecraft:air", 0,
                RecipeJsonIngredients.items(source), json);
    }
}
