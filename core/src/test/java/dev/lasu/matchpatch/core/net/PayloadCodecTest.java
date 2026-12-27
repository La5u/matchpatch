package dev.lasu.matchpatch.core.net;

import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.GapAnalyzer;
import dev.lasu.matchpatch.core.analyze.HardcodedRecipeFinding;
import dev.lasu.matchpatch.core.analyze.RecipeCollisionFinding;
import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.AlmostUnifiedState;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.config.EveryCompatState;
import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.model.DemoSnapshotFactory;
import dev.lasu.matchpatch.core.analyze.RecipeConditions;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.RecipeGridInfo;
import dev.lasu.matchpatch.core.server.ApplyState;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PayloadCodecTest {
    private static final String SHAPED = "minecraft:crafting_shaped";
    private static final String SHAPELESS = "minecraft:crafting_shapeless";
    private static final String SMELTING = "minecraft:smelting";

    @Test
    void roundTripsACompleteResponseThroughChunks() {
        var snapshot = DemoSnapshotFactory.create();
        var report = GapAnalyzer.analyze(snapshot);
        var grids = UiSyncPayload.buildRecipeGrids(snapshot, report);
        assertFalse(grids.isEmpty());
        var payload = new OpenUiPayload(report,
                new ApplyState(null, false, null, null, true, List.of(new ApplyState.Target("world", "This World", "é"))),
                new DraftState(null, null, null, "kubejs", 5),
                new EveryCompatState(true, true, Map.of("mod", Map.of("fir", false)), Map.of()),
                new AlmostUnifiedState(true, true, List.of("minecraft"), List.of(), List.of()),
                true, "This World", "datapack", grids);
        var response = new ActionResponse(true, "Saved", true, payload);
        var chunks = PayloadCodec.splitChunks(PayloadCodec.encodeGzip(response), 100);
        assertTrue(chunks.size() > 1);
        assertEquals(response, PayloadCodec.decodeGzip(PayloadCodec.reassembleChunks(chunks), ActionResponse.class));
    }

    @Test
    void roundTripsRequestsWithNullFields() {
        for (ActionType type : ActionType.values()) {
            var request = new ActionRequest(type, null, new EveryCompatEdits(Map.of(), Map.of("mod", Map.of("chair", true))),
                    new AlmostUnifiedEdits(null, List.of()), null, "project");
            assertEquals(request, PayloadCodec.decodeGzip(PayloadCodec.encodeGzip(request), ActionRequest.class));
        }
    }

    @Test
    void rejectsOversizedAndMalformedData() {
        byte[] bomb = PayloadCodec.encodeGzip("x".repeat(998));
        assertEquals(998, PayloadCodec.decodeGzip(bomb, String.class, 1000).length());
        assertThrows(IllegalArgumentException.class, () -> PayloadCodec.decodeGzip(bomb, String.class, 999));
        for (byte[] bad : List.of(new byte[0], new byte[]{1, 2, 3}, Arrays.copyOf(bomb, bomb.length / 2),
                PayloadCodec.encodeGzip(null), PayloadCodec.encodeGzip(List.of(1)),
                PayloadCodec.encodeGzip(Map.of("recipeGrids", List.of(Map.of("slots3x3", List.of())))))) {
            assertThrows(IllegalArgumentException.class, () -> PayloadCodec.decodeGzip(bad, OpenUiPayload.class));
        }
    }

    @Test
    void splitsAtExactBoundaries() {
        byte[] data = new byte[10];
        new Random(1).nextBytes(data);
        int[][] expected = {{1, 10}, {3, 4}, {5, 2}, {9, 2}, {10, 1}, {Integer.MAX_VALUE, 1}};
        for (int[] test : expected) {
            var chunks = PayloadCodec.splitChunks(data, test[0]);
            assertEquals(test[1], chunks.size());
            assertTrue(chunks.stream().allMatch(chunk -> chunk.length > 0 && chunk.length <= test[0]));
            assertArrayEquals(data, PayloadCodec.reassembleChunks(chunks));
        }
        assertEquals(List.of(), PayloadCodec.splitChunks(new byte[0], 5));
        assertEquals(0, PayloadCodec.reassembleChunks(List.of()).length);
        assertThrows(IllegalArgumentException.class, () -> PayloadCodec.splitChunks(data, 0));
    }

    @Test
    void placesShapedIngredientsByPattern() {
        var grid = grid(recipe(SHAPED, """
                {"type":"minecraft:crafting_shaped","pattern":["PP"," S"],"result":{"item":"test:result","count":4},
                 "key":{"P":[{"item":"oak_planks"},{"tag":"forge:planks"}],"S":{"item":"minecraft:stick"}}}
                """));
        var planks = List.of("minecraft:oak_planks", "#forge:planks");
        assertEquals(new RecipeGridInfo("test:recipe", SHAPED, "test:result", 4,
                slots(Map.of(0, planks, 1, planks, 4, List.of("minecraft:stick"))), true), grid);
    }

    @Test
    void placesShapelessIngredientsInOrder() {
        var grid = grid(recipe(SHAPELESS, """
                {"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:cod"},"#c:foods","minecraft:bowl",
                 {"type":"neoforge:compound","children":[{"item":"minecraft:egg"},{"tag":"c:eggs"}]}]}
                """));
        assertFalse(grid.shaped());
        assertEquals(slots(Map.of(0, List.of("minecraft:cod"), 1, List.of("#c:foods"), 2, List.of("minecraft:bowl"),
                3, List.of("minecraft:egg", "#c:eggs"))), grid.slots3x3());
    }

    @Test
    void placesCookingIngredientsInTheCenter() {
        var grid = grid(recipe(SMELTING, """
                {"type":"minecraft:smelting","ingredient":[{"item":"minecraft:iron_ore"},{"tag":"forge:raw_iron"}],
                 "result":"minecraft:iron_ingot"}
                """));
        assertFalse(grid.shaped());
        assertEquals(slots(Map.of(4, List.of("minecraft:iron_ore", "#forge:raw_iron"))), grid.slots3x3());
    }

    @Test
    void previewsAndEditsTheFirstEnabledConditionalBranchOfTheSameType() {
        var recipe = recipe(SMELTING, """
                {"type":"forge:conditional","recipes":[
                 {"conditions":[{"type":"forge:false"}],"recipe":{"type":"minecraft:smelting","ingredient":{"item":"minecraft:dirt"}}},
                 {"conditions":[],"recipe":{"type":"minecraft:smelting","ingredient":{"item":"minecraft:sand"}}}]}
                """);
        var snapshot = new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), List.of(), Map.of(), List.of(recipe));
        var grid = UiSyncPayload.recipeGrid(recipe, null, new RecipeConditions(snapshot));
        assertEquals(slots(Map.of(4, List.of("minecraft:sand"))), grid.slots3x3());
        assertEquals(Boolean.FALSE, UiSyncPayload.recipeGrid(recipe).editableInputs());

        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(),
                List.of(new PatchPlan.RecipeRewrite(recipe.id(), "minecraft:sand", "item:minecraft:clay_ball", null, 4)),
                List.of());
        var branches = DatapackExporter.rewrittenRecipes(snapshot, plan).get(recipe.id()).getAsJsonArray("recipes");
        assertEquals("minecraft:dirt", branches.get(0).getAsJsonObject().getAsJsonObject("recipe")
                .getAsJsonObject("ingredient").get("item").getAsString());
        assertEquals("minecraft:clay_ball", branches.get(1).getAsJsonObject().getAsJsonObject("recipe")
                .getAsJsonObject("ingredient").get("item").getAsString());
    }

    @Test
    void fallsBackToLiveIngredients() {
        var cod = new IngredientRef("item", "minecraft:cod", 2);
        var fish = new IngredientRef("tag", "forge:fish", 1);
        var crafting = slots(Map.of(0, List.of("minecraft:cod"), 1, List.of("minecraft:cod"), 2, List.of("#forge:fish")));
        String oversized = "{\"pattern\":[\"AAAA\"],\"key\":{\"A\":{\"item\":\"minecraft:cod\"}}}";
        for (String json : new String[]{null, "{broken", "[]", "{}", oversized}) {
            var grid = grid(recipe(SHAPED, json, cod, fish));
            assertEquals(crafting, grid.slots3x3());
            assertFalse(grid.shaped());
        }
        assertEquals(slots(Map.of(4, List.of("minecraft:cod", "#forge:fish"))),
                grid(recipe(SMELTING, null, cod, fish)).slots3x3());
        assertEquals(slots(Map.of(0, List.of("minecraft:cod"), 1, List.of("#forge:fish"))),
                grid(recipe("example:machine", null, cod, fish)).slots3x3());
    }

    @Test
    void listsReferencedRecipesFirstThenEveryOtherRecipeOnce() {
        var recipes = List.of(named("a"), named("b"), named("c"), named("unused"));
        var report = report(List.of(hardcoded("b"), hardcoded("b"), hardcoded("missing")),
                List.of(collision("a", "b"), collision("a", "c")));
        assertEquals(List.of("b", "a", "c", "unused"), UiSyncPayload.buildRecipeGrids(snapshot(recipes), report).stream()
                .map(RecipeGridInfo::recipeId).toList());
    }

    private static RecipeGridInfo grid(RecipeInfo recipe) {
        var grids = UiSyncPayload.buildRecipeGrids(snapshot(List.of(recipe)),
                report(List.of(hardcoded(recipe.id())), List.of()));
        assertEquals(1, grids.size());
        return grids.get(0);
    }

    private static List<List<String>> slots(Map<Integer, List<String>> filled) {
        List<List<String>> slots = new ArrayList<>(Collections.nCopies(9, List.of()));
        filled.forEach(slots::set);
        return slots;
    }

    private static RecipeInfo recipe(String type, String json, IngredientRef... ingredients) {
        return new RecipeInfo("test:recipe", "test", type, "test:result", 4, List.of(ingredients), json);
    }

    private static RecipeInfo named(String id) {
        return new RecipeInfo(id, "test", SHAPELESS, "test:result", 1, List.of(), null);
    }

    private static HardcodedRecipeFinding hardcoded(String recipeId) {
        return new HardcodedRecipeFinding("finding", recipeId, "test", SHAPED, "test:result", 1,
                "minecraft:cod", "forge:fish", "food", 1, "", true, null);
    }

    private static RecipeCollisionFinding collision(String a, String b) {
        return new RecipeCollisionFinding("collision", a, b, "test", "test", "crafting", "a", "b", "", "");
    }

    private static RegistrySnapshot snapshot(List<RecipeInfo> recipes) {
        return new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), List.of(), Map.of(), recipes);
    }

    private static AuditReport report(List<HardcodedRecipeFinding> hardcoded, List<RecipeCollisionFinding> collisions) {
        return new AuditReport("1.20.1", "forge", "forge", null, List.of(), hardcoded, List.of(), null,
                collisions, List.of(), List.of());
    }
}
