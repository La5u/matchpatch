package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeCollisionDetectorTest {
    @Test
    void trimsPaddingAndMatchesMirrorsWithoutIgnoringEmptyGridCells() {
        var padded = shaped("a:padded", "minecraft:stick", """
                "pattern":["   "," AB"," A "],"key":{"A":{"item":"oak_planks"},"B":{"tag":"forge:logs"}}
                """);
        var mirrored = shaped("b:mirror", "minecraft:ladder", """
                "pattern":["XY"," Y"],"key":{"X":{"item":"oak_log"},"Y":{"item":"oak_planks"}}
                """);
        var differentlyPlaced = shaped("c:other", "minecraft:chest", """
                "pattern":["X ","YY"],"key":{"X":{"item":"oak_log"},"Y":{"item":"oak_planks"}}
                """);
        var finding = onlyCollision(padded, mirrored, differentlyPlaced);
        assertEquals("a:padded", finding.recipeA());
        assertEquals("b:mirror", finding.recipeB());
        assertEquals("a", finding.modA());
        assertEquals("b", finding.modB());
        assertEquals("minecraft:crafting_shaped", finding.recipeType());
        assertEquals("minecraft:stick", finding.resultA());
        assertEquals("minecraft:ladder", finding.resultB());
        assertEquals("minecraft:oak_planks, minecraft:oak_log / minecraft:oak_planks, —", finding.conflictingInput());
    }

    @Test
    void matchesShapelessMultisetsUsingAnAssignmentAndCountsRepeatedSlots() {
        var flexible = shapeless("a:flexible", "minecraft:stick",
                "[[{\"item\":\"oak_log\"},{\"item\":\"birch_log\"}],{\"item\":\"oak_log\"}]");
        var exact = shapeless("b:exact", "minecraft:ladder", "[{\"item\":\"oak_log\"},{\"item\":\"birch_log\"}]");
        var tooFew = shapeless("c:too_few", "minecraft:chest", "[{\"item\":\"oak_log\"}]");
        assertEquals("minecraft:birch_log + minecraft:oak_log", onlyCollision(flexible, exact, tooFew).conflictingInput());

        var reordered = shapeless("c:reordered", "minecraft:chest", "[{\"item\":\"birch_log\"},{\"item\":\"oak_log\"}]");
        assertEquals(1, detect(flexible, exact, reordered).stream().map(f -> f.conflictingInput()).distinct().count());
        var either = "[{\"item\":\"oak_log\"},{\"item\":\"birch_log\"}]";
        var tagLast = List.of(shapeless("a:one", "minecraft:stick", "[{\"item\":\"oak_log\"}," + either + "]"),
                shapeless("b:two", "minecraft:ladder", "[" + either + ",{\"item\":\"oak_log\"}]"),
                shapeless("c:three", "minecraft:chest", "[{\"item\":\"oak_log\"}," + either + "]"));
        var found = detect(tagLast.get(0), tagLast.get(1), tagLast.get(2));
        assertEquals(3, found.size());
        assertEquals(1, found.stream().map(f -> f.conflictingInput()).distinct().count());

        found = detect(tagLast.get(0), shapeless("b:any", "minecraft:ladder", "[" + either + "," + either + "]"), tagLast.get(2));
        assertEquals(3, found.size());
        assertEquals(1, found.stream().map(f -> f.conflictingInput()).distinct().count());

        var insufficient = shapeless("a:insufficient", "minecraft:stick",
                "[{\"item\":\"oak_log\"},{\"item\":\"oak_log\"}]");
        assertTrue(detect(insufficient, exact).isEmpty());
    }

    @Test
    void rendersTheShapedGridForCrossSerializerMatches() {
        var shapeless = shapeless("a:shapeless", "minecraft:stick",
                "[{\"item\":\"oak_log\"},{\"item\":\"oak_planks\"}]");
        var shaped = shaped("z:shaped", "minecraft:ladder", """
                "pattern":["A "," B"],"key":{"A":{"item":"oak_planks"},"B":{"item":"oak_log"}}
                """);
        var finding = onlyCollision(shaped, shapeless);
        assertEquals("minecraft:crafting", finding.recipeType());
        assertEquals("minecraft:oak_planks, — / —, minecraft:oak_log", finding.conflictingInput());
    }

    @ParameterizedTest
    @ValueSource(strings = {"smelting", "blasting", "smoking", "campfire_cooking"})
    void matchesCookingWithinTheSameStation(String station) {
        var tag = recipe("a:tag", station, "minecraft:charcoal", "\"ingredient\":{\"tag\":\"forge:logs\"}");
        var exact = recipe("b:exact", station, "minecraft:coal", "\"ingredient\":{\"item\":\"oak_log\"}");
        var other = recipe("c:another_station", station.equals("smelting") ? "blasting" : "smelting",
                "minecraft:diamond", "\"ingredient\":{\"item\":\"oak_log\"}");
        var sameResult = recipe("d:same_result", station, "minecraft:coal", "\"ingredient\":{\"item\":\"birch_log\"}");
        assertEquals("minecraft:oak_log", onlyCollision(tag, exact, other).conflictingInput());
        assertTrue(detect(exact, sameResult).isEmpty());
    }

    @Test
    void skipsMissingAndEmptySelectorsAndCustomPredicates() {
        var exact = shapeless("a:exact", "minecraft:stick", "[{\"item\":\"oak_log\"}]");
        var sameOutput = shapeless("b:same_output", "minecraft:stick", "[{\"tag\":\"forge:logs\"}]");
        var empty = shapeless("c:empty", "minecraft:ladder", "[{\"tag\":\"forge:missing\"}]");
        var predicate = shapeless("d:predicate", "minecraft:ladder",
                "[{\"item\":\"oak_log\",\"type\":\"forge:nbt\",\"nbt\":\"{}\"}]");
        var missing = new RecipeInfo("e:missing", "e", exact.type(), "minecraft:ladder", 1, List.of(), null);
        var invalid = new RecipeInfo("f:invalid", "f", exact.type(), "minecraft:ladder", 1, List.of(), "{");
        var incomplete = recipe("g:incomplete", "crafting_shapeless", "minecraft:ladder", "\"unused\":null");
        assertTrue(detect(exact, sameOutput, empty, predicate, missing, invalid, incomplete).isEmpty());
    }

    @Test
    void excludesInactiveAndMutuallyExclusiveStaticRecipes() {
        String ingredient = "\"ingredient\":{\"item\":\"oak_log\"},";
        String flag = "{\"type\":\"example:flag\",\"flag\":\"variant\"}";
        var disabled = recipe("a:disabled", "smelting", "minecraft:iron_ingot",
                ingredient + "\"conditions\":[{\"type\":\"forge:false\"}]");
        var missingMod = recipe("b:missing_mod", "smelting", "minecraft:diamond",
                ingredient + "\"conditions\":[{\"type\":\"forge:mod_loaded\",\"modid\":\"missing\"}]");
        var a = recipe("c:a", "smelting", "minecraft:charcoal",
                ingredient + "\"conditions\":[" + flag + "]");
        var b = recipe("d:b", "smelting", "minecraft:coal", ingredient
                + "\"conditions\":[{\"type\":\"forge:not\",\"value\":" + flag + "}]");
        var c = recipe("e:c", "smelting", "minecraft:charcoal", ingredient
                + "\"conditions\":[{\"type\":\"forge:and\",\"values\":[{\"type\":\"forge:true\"},"
                + "{\"type\":\"forge:not\",\"value\":" + flag + "}]}]");
        var snapshot = new RegistrySnapshot("1.20.1", "forge", "forge", "",
                List.of(new ModInfo("example", "Example", "1")), List.of(), Map.of(), List.of(disabled, missingMod, a, b, c));
        var report = GapAnalyzer.analyze(snapshot);
        assertEquals(1, report.summary().collisionCount());
        assertEquals("d:b", report.recipeCollisions().get(0).recipeA());
        assertEquals("e:c", report.recipeCollisions().get(0).recipeB());
        assertTrue(report.recipeCollisions().get(0).reason().contains("load conditions"));
    }

    private static RecipeCollisionFinding onlyCollision(RecipeInfo... recipes) {
        var findings = detect(recipes);
        assertEquals(1, findings.size(), findings.toString());
        return findings.get(0);
    }

    @Test
    void detectsCollisionsInTheFirstEnabledForgeConditionalBranch() {
        var conditional = new RecipeInfo("botanicalmachinery:mechanical_mana_infuser", "botanicalmachinery",
                "minecraft:crafting_shaped", "botanicalmachinery:mechanical_mana_infuser", 1, List.of(), """
                {"type":"forge:conditional","recipes":[
                  {"conditions":[{"type":"forge:mod_loaded","modid":"mythicbotany"}],
                   "recipe":{"type":"minecraft:crafting_shaped","pattern":["A"],"key":{"A":{"item":"oak_log"}},
                             "result":{"item":"botanicalmachinery:mechanical_mana_infuser"}}},
                  {"conditions":[{"type":"forge:true"}],"recipe":{"type":"libx:empty"}}
                ]}
                """);
        var other = shaped("example:alternate", "minecraft:stick",
                "\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"oak_log\"}}");
        var recipes = List.of(conditional, other);
        var missing = new RegistrySnapshot("1.20.1", "forge", "forge", "",
                List.of(new ModInfo("botanicalmachinery", "Botanical Machinery", "1")), List.of(), Map.of(), recipes);
        var loaded = new RegistrySnapshot("1.20.1", "forge", "forge", "",
                List.of(new ModInfo("mythicbotany", "MythicBotany", "1")), List.of(), Map.of(), recipes);
        assertTrue(RecipeCollisionDetector.detect(missing).isEmpty());
        var collisions = RecipeCollisionDetector.detect(loaded);
        assertEquals(1, collisions.size());
        assertEquals("minecraft:oak_log", collisions.get(0).conflictingInput());
    }

    @Test
    void detects26_2StringIngredientCollisionsAcrossShapedShapelessAndCooking() {
        var shapedA = new RecipeInfo("a:shaped", "a", "minecraft:crafting_shaped", "minecraft:stick", 1, List.of(), """
                {"type":"minecraft:crafting_shaped","pattern":["AB"],"key":{"A":"oak_planks","B":"#minecraft:logs"},
                 "result":{"id":"minecraft:stick"}}
                """);
        var shapedB = new RecipeInfo("b:shaped", "b", "minecraft:crafting_shaped", "minecraft:ladder", 1, List.of(), """
                {"type":"minecraft:crafting_shaped","pattern":["XY"],"key":{"X":["minecraft:oak_log","minecraft:spruce_log"],"Y":"minecraft:oak_planks"},
                 "result":{"id":"minecraft:ladder"}}
                """);
        var finding = onlyCollision(shapedA, shapedB);
        assertEquals("minecraft:oak_planks, minecraft:oak_log", finding.conflictingInput());

        var shapeless = new RecipeInfo("c:shapeless", "c", "minecraft:crafting_shapeless", "minecraft:chest", 1, List.of(), """
                {"type":"minecraft:crafting_shapeless","ingredients":["#forge:logs","minecraft:oak_planks"],
                 "result":{"id":"minecraft:chest"}}
                """);
        assertEquals(3, detect(shapedA, shapedB, shapeless).size());

        var cookA = new RecipeInfo("a:cook", "a", "minecraft:smelting", "minecraft:charcoal", 1, List.of(), """
                {"type":"minecraft:smelting","ingredient":"#minecraft:logs","result":{"id":"minecraft:charcoal"}}
                """);
        var cookB = new RecipeInfo("b:cook", "b", "minecraft:smelting", "minecraft:coal", 1, List.of(), """
                {"type":"minecraft:smelting","ingredient":"oak_log","result":{"id":"minecraft:coal"}}
                """);
        assertEquals("minecraft:oak_log", onlyCollision(cookA, cookB).conflictingInput());

        var broken = new RecipeInfo("d:broken", "d", "minecraft:smelting", "minecraft:diamond", 1, List.of(), """
                {"type":"minecraft:smelting","ingredient":"#","result":{"id":"minecraft:diamond"}}
                """);
        var air = new RecipeInfo("e:air", "e", "minecraft:smelting", "minecraft:emerald", 1, List.of(), """
                {"type":"minecraft:smelting","ingredient":"minecraft:air","result":{"id":"minecraft:emerald"}}
                """);
        assertEquals(1, detect(cookA, cookB, broken, air).size());
    }

    private static List<RecipeCollisionFinding> detect(RecipeInfo... recipes) {
        return RecipeCollisionDetector.detect(new RegistrySnapshot("1.20.1", "forge", "forge", "",
                List.of(), List.of(), Map.of("forge:logs", List.of("#minecraft:logs"),
                "minecraft:logs", List.of("minecraft:oak_log", "minecraft:birch_log")), List.of(recipes)));
    }

    private static RecipeInfo shaped(String id, String result, String properties) {
        return recipe(id, "crafting_shaped", result, properties);
    }

    private static RecipeInfo shapeless(String id, String result, String ingredients) {
        return recipe(id, "crafting_shapeless", result, "\"ingredients\":" + ingredients);
    }

    private static RecipeInfo recipe(String id, String type, String result, String properties) {
        return new RecipeInfo(id, ItemNames.namespace(id), "minecraft:" + type, result, 1, List.of(),
                "{\"type\":\"" + type + "\"," + properties + ",\"result\":{\"item\":\"" + result + "\"}}");
    }
}
