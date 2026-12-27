package dev.lasu.matchpatch.core.export;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExporterTest {
    @TempDir
    Path temporaryDirectory;

    @ParameterizedTest
    @CsvSource({"1.20.1,forge,recipes,tags/items,conditions", "1.21.1,neoforge,recipe,tags/item,neoforge:conditions"})
    void bridgesTagsAndDisablesRecipesWithLoaderConditions(String version, String loader, String recipeDirectory,
                                                           String tagDirectory, String key) {
        var plan = new PatchPlan(version, loader, "test",
                List.of(new PatchPlan.TagAddition("#forge:milk", List.of("#c:buckets/milk", "example:milk"))),
                List.of(new PatchPlan.RecipeRewrite("example:cooking/milk", "example:milk", "forge:milk", null)),
                List.of(), List.of("example:cooking/milk", "example:cooking/milk"));

        var files = DatapackExporter.export(snapshot(version), plan);
        assertEquals(parse("""
                {"replace":false,"values":[{"id":"#c:buckets/milk","required":false},{"id":"example:milk","required":false}]}
                """), object(files, "data/forge/" + tagDirectory + "/milk.json"));
        assertEquals(parse("""
                {"%s":[{"type":"%s:false"}]}
                """.formatted(key, loader)), object(files, "data/example/" + recipeDirectory + "/cooking/milk.json"));
        String script = KubeJSExporter.exportScript(plan);
        assertTrue(script.contains("event.add(\"forge:milk\", \"#c:buckets/milk\")"));
        assertTrue(script.contains("event.add(\"forge:milk\", [\"example:milk\"])"));
        assertEquals(1, script.lines().filter(line -> line.contains("event.remove({ id: \"example:cooking/milk\" })")).count());
        assertFalse(script.contains("replaceInput"));
    }

    @Test
    void readsOlderPatchPlansWithoutRemovals() {
        var plan = new com.google.gson.Gson().fromJson("""
                {"mcVersion":"1.20.1","loader":"forge","tagAdditions":[]}
                """, PatchPlan.class);
        assertEquals(List.of(), plan.recipeRemovals());
    }

    @Test
    void exportsForgePackAndMergesTagAdditionsAndRewrites() {
        RecipeInfo stew = recipe("farmersdelight:cooking/fish_stew", "farmersdelight:cooking", "farmersdelight:fish_stew", """
                {
                  "type": "farmersdelight:cooking",
                  "ingredients": [
                    [{"item": "minecraft:cod"}, {"item": "minecraft:salmon"}],
                    {"item": "minecraft:brown_mushroom"},
                    {"item": "cod"},
                    {"tag": "forge:vegetables"}
                  ],
                  "container": {"item": "minecraft:bowl"},
                  "result": {"item": "farmersdelight:fish_stew"},
                  "cookingtime": 200,
                  "experience": 0.35,
                  "forge:conditions": [{"type": "forge:item_exists", "item": "minecraft:cod"}]
                }
                """);
        PatchPlan plan = new PatchPlan("1.20.1", "forge", "Match & Patch", List.of(
                new PatchPlan.TagAddition("forge:raw_fishes", List.of("aquaculture:atlantic_cod")),
                new PatchPlan.TagAddition("forge:raw_fishes", List.of("tide:trout", "aquaculture:atlantic_cod"))
        ), List.of(
                rewrite(stew, "minecraft:cod", "forge:raw_fishes", null),
                rewrite(stew, "minecraft:brown_mushroom", "forge:mushrooms", 3)
        ), List.of(conversion()));

        Map<String, String> files = DatapackExporter.export(snapshot("1.20.1", stew), plan);

        JsonObject metadata = object(files, "pack.mcmeta").getAsJsonObject("pack");
        assertEquals(15, metadata.get("pack_format").getAsInt());
        assertEquals("Match & Patch", metadata.get("description").getAsString());
        assertEquals(parse("""
                {"replace": false, "values": [{"id":"aquaculture:atlantic_cod","required":false},{"id":"tide:trout","required":false}]}
                """), object(files, "data/forge/tags/items/raw_fishes.json"));
        assertEquals(parse("""
                {
                  "type": "farmersdelight:cooking",
                  "ingredients": [
                    [{"tag": "forge:raw_fishes"}, {"item": "minecraft:salmon"}],
                    {"tag": "forge:mushrooms"},
                    {"tag": "forge:raw_fishes"},
                    {"tag": "forge:vegetables"}
                  ],
                  "container": {"item": "minecraft:bowl"},
                  "result": {"item": "farmersdelight:fish_stew", "count": 3},
                  "cookingtime": 200,
                  "experience": 0.35,
                  "forge:conditions": [{"type": "forge:item_exists", "item": "minecraft:cod"}]
                }
                """), object(files, "data/farmersdelight/recipes/cooking/fish_stew.json"));
        assertEquals(parse("""
                {"type": "minecraft:crafting_shapeless", "ingredients": [{"item": "tide:trout"}],
                 "result": {"item": "farmersdelight:cod_slice", "count": 4}}
                """), object(files, "data/matchpatch/recipes/conversions/trout.json"));
    }

    @Test
    void exportsNeoForgePackWithModernStackIds() {
        RecipeInfo pie = recipe("farm_and_charm:stove/apple_pie", "farm_and_charm:stove", "bakery:apple_pie", """
                {"type": "farm_and_charm:stove", "ingredients": [{"item": "minecraft:apple"}],
                 "result": {"id": "bakery:apple_pie", "count": 1}}
                """);
        PatchPlan plan = new PatchPlan("1.21.1", "neoforge", "Match & Patch", List.of(
                new PatchPlan.TagAddition("c:foods/apple", List.of("othermod:green_apple"))
        ), List.of(rewrite(pie, "minecraft:apple", "c:foods/apple", 5)), List.of(conversion()));

        Map<String, String> files = DatapackExporter.export(snapshot("1.21.1", pie), plan);

        assertEquals(48, object(files, "pack.mcmeta").getAsJsonObject("pack").get("pack_format").getAsInt());
        assertTrue(files.containsKey("data/c/tags/item/foods/apple.json"));
        assertEquals(parse("""
                {"type": "farm_and_charm:stove", "ingredients": [{"tag": "c:foods/apple"}],
                 "result": {"id": "bakery:apple_pie", "count": 5}}
                """), object(files, "data/farm_and_charm/recipe/stove/apple_pie.json"));
        assertEquals(parse("""
                {"type": "minecraft:crafting_shapeless", "ingredients": [{"item": "tide:trout"}],
                 "result": {"id": "farmersdelight:cod_slice", "count": 4}}
                """), object(files, "data/matchpatch/recipe/conversions/trout.json"));
    }

    @ParameterizedTest
    @CsvSource({
            "1.20.1, data/origins/tags/items/meat.json",
            "1.21.1, data/origins/tags/item/meat.json"
    })
    void exportsApprovedOriginsMeatAddition(String version, String tagPath) {
        RegistrySnapshot snapshot = snapshot(version);
        PatchPlan plan = new PatchPlan(version, snapshot.loader(), "Match & Patch",
                List.of(new PatchPlan.TagAddition("origins:meat", List.of("aquaculture:atlantic_cod"))),
                List.of(), List.of());

        Map<String, String> files = DatapackExporter.export(snapshot, plan);

        assertEquals(Set.of("pack.mcmeta", tagPath), files.keySet());
        assertEquals(parse("""
                {"replace": false, "values": [{"id":"aquaculture:atlantic_cod","required":false}]}
                """), object(files, tagPath));
        assertTrue(KubeJSExporter.exportScript(plan).contains("""
                ServerEvents.tags('item', event => {
                  event.add("origins:meat", ["aquaculture:atlantic_cod"]);
                });
                """));
    }

    @Test
    void itemEditsNeverRewriteAFluidOrItsMetadataEvenForTheSameId() {
        var mixing = recipe("test:honey", "create:mixing", "example:candy", """
                {"type":"create:mixing","ingredients":[{"item":"example:honey"},
                  {"type":"neoforge:single","amount":100,"fluid":"example:honey"},
                  {"tag":"c:honey"},{"type":"neoforge:tag","amount":100,"tag":"c:honey"},
                  {"type":"neoforge:components","amount":25,"fluids":"example:honey","components":{"item":"example:honey"}}],
                 "results":[{"id":"example:candy"}],"detail":{"item":"example:honey"}}
                """);
        var snapshot = snapshot("1.21.1", mixing);
        var changes = new PatchPlan("1.21.1", "neoforge", "test", List.of(), List.of(
                rewrite(mixing, "example:honey", "c:foods/honey", null),
                rewrite(mixing, "#c:honey", "item:example:sugar", null)), List.of());
        var expected = parse(mixing.rawJson()).getAsJsonObject();
        expected.getAsJsonArray("ingredients").set(0, parse("{\"tag\":\"c:foods/honey\"}"));
        expected.getAsJsonArray("ingredients").set(2, parse("{\"item\":\"example:sugar\"}"));
        assertEquals(expected, object(DatapackExporter.export(snapshot, changes), "data/test/recipe/honey.json"));
        assertEquals(expected, object(KubeJSExporter.export(snapshot, changes), "kubejs/data/test/recipe/honey.json"));
        var slots = UiSyncPayload.recipeGrid(mixing).slots3x3();
        assertEquals(List.of("#c:honey"), slots.get(2));
        assertTrue(slots.get(3).isEmpty());
    }

    @Test
    void refusesItemEditsThatTargetOnlyFluidFieldsOrOutputs() {
        var mixing = recipe("test:tea", "create:mixing", "minecraft:air", """
                {"type":"create:mixing","ingredients":[{"tag":"minecraft:leaves"},
                  {"type":"neoforge:single","amount":250,"fluid":"minecraft:water"},
                  {"type":"neoforge:tag","amount":250,"tag":"c:milk"}],"results":[{"amount":500,"id":"create:tea"}]}
                """);
        var snapshot = snapshot("1.21.1", mixing);
        for (var edit : List.of(rewrite(mixing, "minecraft:water", "c:water", null),
                rewrite(mixing, "#c:milk", "item:example:milk", null),
                new PatchPlan.RecipeRewrite(mixing.id(), "#c:milk", "#c:foods/milk", null, 2),
                new PatchPlan.RecipeRewrite(mixing.id(), null, "item:example:milk", null, 3),
                rewrite(mixing, null, null, 2))) {
            var plan = new PatchPlan("1.21.1", "neoforge", "test", List.of(), List.of(edit), List.of());
            assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(snapshot, plan), edit.toString());
        }
        assertEquals(false, UiSyncPayload.recipeGrid(mixing).editableOutput());
    }

    @Test
    void protectsSingleFluidOutputsAndComplexSlots() {
        var machine = recipe("test:juicer", "test:juicer", "minecraft:air", """
                {"type":"test:juicer","ingredient":{"item":"minecraft:apple","count":3},
                 "result":{"fluid":"test:juice","amount":100}}
                """);
        var snapshot = snapshot("1.20.1", machine);
        for (var edit : List.of(rewrite(machine, null, null, 2),
                new PatchPlan.RecipeRewrite(machine.id(), "minecraft:apple", "item:example:pear", null, 4))) {
            var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(edit), List.of());
            assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(snapshot, plan));
        }
    }

    @Test
    void preservesCreateRecipeFluidsByproductsAndNestedSteps() {
        RecipeInfo assembly = recipe("create:assembly/test", "create:sequenced_assembly", "minecraft:cod", """
                {
                  "type": "create:sequenced_assembly",
                  "ingredient": {"item": "minecraft:cod"},
                  "loops": 3,
                  "sequence": [
                    {
                      "type": "create:deploying",
                      "ingredients": [{"item": "create:incomplete_test"}, {"item": "minecraft:cod"}],
                      "results": [{"item": "create:incomplete_test"}]
                    }
                  ],
                  "transitionalItem": {"item": "minecraft:cod"},
                  "results": [
                    {"fluid": "minecraft:water", "amount": 250},
                    {"item": "minecraft:salmon", "chance": 0.1},
                    {"item": "minecraft:cod", "chance": 0.9}
                  ]
                }
                """);
        PatchPlan plan = new PatchPlan("1.20.1", "forge", "Match & Patch", List.of(),
                List.of(rewrite(assembly, "minecraft:cod", "forge:raw_fishes", 2)), List.of());

        Map<String, String> files = DatapackExporter.export(snapshot("1.20.1", assembly), plan);

        assertEquals(parse("""
                {
                  "type": "create:sequenced_assembly",
                  "ingredient": {"tag": "forge:raw_fishes"},
                  "loops": 3,
                  "sequence": [
                    {
                      "type": "create:deploying",
                      "ingredients": [{"item": "create:incomplete_test"}, {"tag": "forge:raw_fishes"}],
                      "results": [{"item": "create:incomplete_test"}]
                    }
                  ],
                  "transitionalItem": {"item": "minecraft:cod"},
                  "results": [
                    {"fluid": "minecraft:water", "amount": 250},
                    {"item": "minecraft:salmon", "chance": 0.1},
                    {"item": "minecraft:cod", "chance": 0.9, "count": 2}
                  ]
                }
                """), object(files, "data/create/recipes/assembly/test.json"));
    }

    @Test
    void preservesModernCreateOutputComponentsAndLegacyItemStackWrappers() {
        RecipeInfo mixing = recipe("create:mixing/test", "create:mixing", "example:flour", """
                {
                  "type": "create:mixing",
                  "ingredients": [{"item": "minecraft:wheat"}, {"fluid": "minecraft:water", "amount": 250}],
                  "results": [
                    {"id": "minecraft:water", "amount": 125},
                    {"id": "minecraft:wheat_seeds", "chance": 0.1},
                    {"item": {"id": "example:flour", "components": {"minecraft:custom_data": {"item": "minecraft:wheat"}}}}
                  ]
                }
                """);
        PatchPlan plan = new PatchPlan("1.21.1", "neoforge", "Match & Patch", List.of(),
                List.of(rewrite(mixing, "minecraft:wheat", "c:crops/wheat", 2)), List.of());

        assertEquals(parse("""
                {
                  "type": "create:mixing",
                  "ingredients": [{"tag": "c:crops/wheat"}, {"fluid": "minecraft:water", "amount": 250}],
                  "results": [
                    {"id": "minecraft:water", "amount": 125},
                    {"id": "minecraft:wheat_seeds", "chance": 0.1},
                    {"item": {"id": "example:flour", "components": {"minecraft:custom_data": {"item": "minecraft:wheat"}}}, "count": 2}
                  ]
                }
                """), object(DatapackExporter.export(snapshot("1.21.1", mixing), plan),
                "data/create/recipe/mixing/test.json"));
    }

    @Test
    void neverEditsAGuessedOutputWhenAFluidOrByproductIsShownAsAnItem() {
        for (String raw : List.of(
                """
                {"type":"estrogen:sponging","input":{"fluid":"estrogen:horse_urine"},
                 "output":"estrogen:filtrated_horse_urine"}
                """,
                """
                {"type":"pack:machine","result":{"id":"pack:residue","count":1}}
                """,
                """
                {"type":"pack:machine","results":[{"id":"pack:residue"},{"id":"pack:oil","amount":100}]}
                """)) {
            var recipe = recipe("pack:filter", parse(raw).getAsJsonObject().get("type").getAsString(),
                    "estrogen:filtrated_horse_urine_bucket", raw);
            assertEquals(Boolean.FALSE, UiSyncPayload.recipeGrid(recipe).editableOutput());
            var changes = new PatchPlan("1.21.1", "neoforge", "test", List.of(),
                    List.of(rewrite(recipe, null, null, 2)), List.of());
            assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(snapshot("1.21.1", recipe), changes));
        }
    }

    @Test
    void countMatchesTheLiveItemWhenTheDefaultNamespaceIsOmitted() {
        RecipeInfo recipe = recipe("pack:grind", "pack:grinding", "minecraft:gravel", """
                {"type":"pack:grinding","results":[{"id":"sand"},{"id":"gravel","count":1}]}
                """);
        var changes = new PatchPlan("1.21.1", "neoforge", "test", List.of(),
                List.of(rewrite(recipe, null, null, 3)), List.of());
        var results = DatapackExporter.rewrittenRecipes(snapshot("1.21.1", recipe), changes)
                .get(recipe.id()).getAsJsonArray("results");
        assertEquals(parse("[{\"id\":\"sand\"},{\"id\":\"gravel\",\"count\":3}]"), results);
    }

    @Test
    void preservesVanillaShapedRecipesAndLegacyStonecuttingResult() {
        RecipeInfo shaped = recipe("example:wood/frame", "minecraft:crafting_shaped", "example:frame", """
                {"type": "minecraft:crafting_shaped", "pattern": ["XX"], "key": {"X": {"item": "minecraft:oak_planks"}},
                 "result": {"item": "example:frame", "count": 1}}
                """);
        RecipeInfo stonecutting = recipe("example:wood/slab", "minecraft:stonecutting", "example:slab", """
                {"type": "minecraft:stonecutting", "ingredient": {"item": "minecraft:oak_planks"},
                 "result": "example:slab", "count": 2}
                """);
        PatchPlan plan = new PatchPlan("1.20.1", "forge", "Match & Patch", List.of(), List.of(
                rewrite(shaped, "minecraft:oak_planks", "minecraft:planks", null),
                rewrite(stonecutting, "minecraft:oak_planks", "minecraft:planks", 4)
        ), List.of());

        Map<String, String> files = DatapackExporter.export(snapshot("1.20.1", shaped, stonecutting), plan);

        assertEquals(parse("""
                {"type": "minecraft:crafting_shaped", "pattern": ["XX"], "key": {"X": {"tag": "minecraft:planks"}},
                 "result": {"item": "example:frame", "count": 1}}
                """), object(files, "data/example/recipes/wood/frame.json"));
        assertEquals(parse("""
                {"type": "minecraft:stonecutting", "ingredient": {"tag": "minecraft:planks"},
                 "result": "example:slab", "count": 4}
                """), object(files, "data/example/recipes/wood/slab.json"));
    }

    @Test
    void writesUtf8FilesAndRejectsDirectoryEscapes() throws IOException {
        Path pack = temporaryDirectory.resolve("pack");
        DatapackExporter.writeToDirectory(pack, Map.of(
                "pack.mcmeta", "Match & Patch 🍎",
                "data/forge/tags/items/raw_fishes.json", "{}"
        ));

        assertEquals("Match & Patch 🍎", Files.readString(pack.resolve("pack.mcmeta")));
        assertEquals("{}", Files.readString(pack.resolve("data/forge/tags/items/raw_fishes.json")));
        assertThrows(IllegalArgumentException.class,
                () -> DatapackExporter.writeToDirectory(pack, Map.of("../escape.json", "{}")));
        assertFalse(Files.exists(temporaryDirectory.resolve("escape.json")));

        Path outside = Files.createDirectory(temporaryDirectory.resolve("outside"));
        Files.createSymbolicLink(pack.resolve("redirect"), outside);
        assertThrows(IOException.class,
                () -> DatapackExporter.writeToDirectory(pack, Map.of("redirect/nested/escape.json", "{}")));
        assertFalse(Files.exists(outside.resolve("nested")));
    }

    @ParameterizedTest
    @CsvSource({"1.20.1,recipes,item,forge:raw_fishes", "1.21.1,recipe,id,c:foods/raw_fish"})
    void kubeJsWritesFullModdedRecipeJsonAndCount(String version, String directory, String stackKey, String tag) {
        RecipeInfo stew = recipe("farmersdelight:cooking/fish_stew", "farmersdelight:cooking", "farmersdelight:fish_stew", """
                {"type":"farmersdelight:cooking","ingredient":"cod",
                 "result":{"%s":"farmersdelight:fish_stew"}, "experience":0.35}
                """.formatted(stackKey));
        var snapshot = snapshot(version, stew);
        var plan = new PatchPlan(version, snapshot.loader(), "test",
                List.of(new PatchPlan.TagAddition(tag, List.of("tide:trout"))),
                List.of(rewrite(stew, "minecraft:cod", tag, 3)), List.of(conversion()));

        var files = KubeJSExporter.export(snapshot, plan);
        assertEquals(parse("""
                {"type":"farmersdelight:cooking","ingredient":{"tag":"%s"},
                 "result":{"%s":"farmersdelight:fish_stew","count":3}, "experience":0.35}
                """.formatted(tag, stackKey)), object(files, "kubejs/data/farmersdelight/" + directory + "/cooking/fish_stew.json"));
        String script = files.get(KubeJSExporter.FILENAME);
        assertTrue(script.contains("ServerEvents.tags"));
        assertTrue(script.contains("event.shapeless"));
        assertFalse(script.contains("replaceInput"));
    }

    @Test
    void rewritesStringsOnlyInIngredientFieldsAndReportsNoMatches() {
        var recipe = recipe("example:machine", "example:machine", "minecraft:cod", """
                {"type":"example:machine","input":["minecraft:cod",{"item":"cod"},{"tag":"minecraft:cod"},"minecraft:salmon"],
                 "description":"minecraft:cod","output":"minecraft:cod","conditions":[{"item":"minecraft:cod"}]}
                """);
        var snapshot = snapshot("1.20.1", recipe);
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(),
                List.of(rewrite(recipe, "minecraft:cod", "minecraft:cod", null)), List.of());
        assertEquals(parse("""
                {"type":"example:machine","input":[{"tag":"minecraft:cod"},{"tag":"minecraft:cod"},{"tag":"minecraft:cod"},"minecraft:salmon"],
                 "description":"minecraft:cod","output":"minecraft:cod","conditions":[{"item":"minecraft:cod"}]}
                """), object(DatapackExporter.export(snapshot, plan), "data/example/recipes/machine.json"));
        var unmatched = new PatchPlan("1.20.1", "forge", "test", List.of(),
                List.of(rewrite(recipe, "minecraft:trout", "forge:fish", null)), List.of());
        String error = assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(snapshot, unmatched)).getMessage();
        assertTrue(error.contains(recipe.id()) && error.contains("No ingredient matching"), error);
    }

    @Test
    void missingRawJsonIsSkippedWithAnActionableWarningInMixedPlans() {
        var generated = recipe("example:runtime", "example:machine", "minecraft:salmon", null);
        var real = recipe("example:json", "example:machine", "minecraft:salmon",
                "{\"ingredient\":\"minecraft:cod\",\"result\":\"minecraft:salmon\"}");
        var snapshot = snapshot("1.20.1", generated, real);
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(
                rewrite(generated, "minecraft:cod", "forge:fish", null),
                rewrite(real, "minecraft:cod", "forge:fish", null)), List.of());
        assertFalse(generated.rewritable());
        assertTrue(real.rewritable());
        assertEquals(Set.of("pack.mcmeta", "data/example/recipes/json.json"), DatapackExporter.export(snapshot, plan).keySet());
        assertEquals(Set.of("kubejs/data/example/recipes/json.json"), KubeJSExporter.export(snapshot, plan).keySet());
        assertTrue(DatapackExporter.rewriteWarnings(snapshot, plan).get(0).contains(generated.id()));
    }

    @Test
    void explicitItemAndTagSelectorsExportAsJsonAndScopedKubeJs() {
        var recipe = recipe("example:stew", "minecraft:crafting_shapeless", "minecraft:rabbit_stew", """
                {"type":"minecraft:crafting_shapeless","ingredients":[{"tag":"forge:vegetables"},"#forge:vegetables",
                  {"item":"minecraft:bowl"}],"result":{"item":"minecraft:rabbit_stew"}}
                """);
        var snapshot = snapshot("1.20.1", recipe);
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(
                rewrite(recipe, "#forge:vegetables", "item:minecraft:carrot", null),
                rewrite(recipe, "minecraft:bowl", "#example:bowls", null)), List.of());
        var datapack = DatapackExporter.export(snapshot, plan);
        assertEquals(parse("""
                [{"item":"minecraft:carrot"},{"item":"minecraft:carrot"},{"tag":"example:bowls"}]
                """), object(datapack, "data/example/recipes/stew.json").get("ingredients"));
        var files = KubeJSExporter.export(snapshot, plan);
        assertEquals(Set.of(KubeJSExporter.FILENAME), files.keySet());
        String script = files.get(KubeJSExporter.FILENAME);
        assertTrue(script.contains("event.replaceInput({ id: \"example:stew\" }, \"#forge:vegetables\", \"minecraft:carrot\");"));
        assertTrue(script.contains("event.replaceInput({ id: \"example:stew\" }, \"minecraft:bowl\", \"#example:bowls\");"));
    }

    @ParameterizedTest
    @CsvSource({"1.20.1,recipes,item", "1.21.1,recipe,id"})
    void outputCountOnlyPreservesFurnaceInputAndTiming(String version, String directory, String stackKey) {
        var recipe = recipe("example:iron", "minecraft:smelting", "minecraft:iron_ingot", """
                {"type":"minecraft:smelting","ingredient":{"tag":"forge:ores/iron"},
                 "result":"minecraft:iron_ingot","cookingtime":240}
                """);
        var snapshot = snapshot(version, recipe);
        var expected = parse("""
                {"type":"minecraft:smelting","ingredient":{"tag":"forge:ores/iron"},
                 "result":{"%s":"minecraft:iron_ingot","count":4},"cookingtime":240}
                """.formatted(stackKey));
        String path = "data/example/" + directory + "/iron.json";
        for (String from : new String[]{null, ""}) {
            var plan = new PatchPlan(version, snapshot.loader(), "test", List.of(),
                    List.of(rewrite(recipe, from, null, 4)), List.of());
            assertEquals(expected, object(DatapackExporter.export(snapshot, plan), path));
            assertEquals(expected, object(KubeJSExporter.export(snapshot, plan), "kubejs/" + path));
        }
    }

    @Test
    void positionalRewritesKeepOtherUsesOfTheSameShapedKeyAndCanFillAnEmptySlot() {
        var recipe = recipe("example:chair", "minecraft:crafting_shaped", "example:chair", """
                {"type":"minecraft:crafting_shaped","pattern":["PP"," P"],"key":{"P":{"item":"minecraft:oak_planks"}},
                 "result":{"item":"example:chair"}}
                """);
        var snapshot = snapshot("1.20.1", recipe);
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(
                rewrite(recipe, "minecraft:oak_planks", "minecraft:planks", null),
                new PatchPlan.RecipeRewrite(recipe.id(), "minecraft:oak_planks", "item:example:fir_planks", null, 0),
                new PatchPlan.RecipeRewrite(recipe.id(), null, "#forge:nails", null, 8)), List.of());
        var expected = parse("""
                {"type":"minecraft:crafting_shaped","pattern":["AP "," P ","  B"],
                 "key":{"P":{"tag":"minecraft:planks"},"A":{"item":"example:fir_planks"},"B":{"tag":"forge:nails"}},
                 "result":{"item":"example:chair"}}
                """);
        String path = "data/example/recipes/chair.json";
        assertEquals(expected, object(DatapackExporter.export(snapshot, plan), path));
        assertEquals(expected, object(KubeJSExporter.export(snapshot, plan), "kubejs/" + path));
    }

    @Test
    void rejectsOutputCountAboveMaxStackSize() {
        var saddle = new RecipeInfo("aether:aether_saddle", "aether", "minecraft:crafting_shaped", "minecraft:saddle", 1,
                List.of(), "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"L\"],"
                + "\"key\":{\"L\":{\"item\":\"minecraft:leather\"}},\"result\":{\"id\":\"minecraft:saddle\"}}");
        var items = List.of(new dev.lasu.matchpatch.core.model.ItemInfo("minecraft:saddle", "minecraft", "Saddle",
                false, 0, 0, false, List.of(), 1));
        var snapshot = new RegistrySnapshot("1.21.1", "neoforge", "c", "2026-12-10T00:00:00Z", List.of(), items,
                Map.of(), List.of(saddle));
        var plan = new PatchPlan("1.21.1", "neoforge", "test", List.of(), List.of(rewrite(saddle, null, null, 2)), List.of());
        var error = assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(snapshot, plan));
        assertTrue(error.getMessage().contains("stacks to 1"), error.getMessage());
    }

    @Test
    void cookingOutputCountsOnlyChangeOnForgeLoaders() {
        var fried = recipe("additionaladditions:fried_egg", "minecraft:smelting", "additionaladditions:fried_egg",
                "{\"type\":\"minecraft:smelting\",\"ingredient\":{\"item\":\"minecraft:egg\"},"
                        + "\"result\":{\"id\":\"additionaladditions:fried_egg\"}}");
        var fabric = new RegistrySnapshot("1.21.1", "fabric", "c", "2026-12-10T00:00:00Z", List.of(), List.of(),
                Map.of(), List.of(fried));
        var plan = new PatchPlan("1.21.1", "fabric", "test", List.of(), List.of(rewrite(fried, null, null, 2)), List.of());
        var error = assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(fabric, plan));
        assertTrue(error.getMessage().contains("always make 1"), error.getMessage());
        assertFalse(UiSyncPayload.buildRecipeGrids(fabric, dev.lasu.matchpatch.core.analyze.GapAnalyzer.analyze(fabric), plan)
                .get(0).editableOutput());
        assertTrue(DatapackExporter.outputCountEditable("minecraft:smelting", "forge"));
        assertTrue(DatapackExporter.outputCountEditable("minecraft:blasting", "neoforge"));
    }

    @Test
    void exports26_2FabricDatapackWithMinMaxFormatStringIngredientsAndRejectsKubeJs() {
        var shaped = recipe("example:chair", "minecraft:crafting_shaped", "example:chair", """
                {"type":"minecraft:crafting_shaped","pattern":["PP"," P"],"key":{"P":"minecraft:oak_planks"},
                 "result":{"id":"example:chair","count":1}}
                """);
        var transmute = recipe("example:dye_box", "minecraft:crafting_transmute", "example:red_box", """
                {"type":"minecraft:crafting_transmute","input":"#minecraft:shulker_boxes","material":"minecraft:red_dye",
                 "result":{"id":"example:red_box","count":1}}
                """);
        var modded = recipe("example:machine", "example:machine", "example:dust", """
                {"type":"example:machine","ingredient":{"item":"minecraft:oak_planks","count":2},
                 "result":{"id":"example:dust","count":1}}
                """);
        var snapshot = new RegistrySnapshot("26.2", "fabric", "c", "2026-12-13T00:00:00Z",
                List.of(), List.of(), Map.of(), List.of(shaped, transmute, modded));
        var plan = new PatchPlan("26.2", "fabric", "Match & Patch 26.2",
                List.of(new PatchPlan.TagAddition("c:dyes/red", List.of("example:crimson_dye"))),
                List.of(
                        rewrite(shaped, "minecraft:oak_planks", "#minecraft:planks", 2),
                        new PatchPlan.RecipeRewrite(shaped.id(), "minecraft:oak_planks", "item:example:fir_planks", null, 0),
                        rewrite(transmute, "minecraft:red_dye", "#c:dyes/red", null),
                        rewrite(modded, "minecraft:oak_planks", "#minecraft:planks", null)),
                List.of(conversion()),
                List.of("example:removed"));

        var files = DatapackExporter.export(snapshot, plan);
        JsonObject pack = object(files, "pack.mcmeta").getAsJsonObject("pack");
        assertFalse(pack.has("pack_format"));
        assertEquals(parse("[107, 1]"), pack.get("min_format"));
        assertEquals(parse("[107, 1]"), pack.get("max_format"));
        assertTrue(files.containsKey("data/c/tags/item/dyes/red.json"));
        assertEquals(parse("""
                {"type":"minecraft:crafting_shaped","pattern":["AP"," P"],
                 "key":{"P":"#minecraft:planks","A":"example:fir_planks"},
                 "result":{"id":"example:chair","count":2}}
                """), object(files, "data/example/recipe/chair.json"));
        assertEquals(parse("""
                {"type":"minecraft:crafting_transmute","input":"#minecraft:shulker_boxes","material":"#c:dyes/red",
                 "result":{"id":"example:red_box","count":1}}
                """), object(files, "data/example/recipe/dye_box.json"));
        assertEquals(parse("""
                {"type":"example:machine","ingredient":{"count":2,"tag":"minecraft:planks"},
                 "result":{"id":"example:dust","count":1}}
                """), object(files, "data/example/recipe/machine.json"));
        assertEquals(parse("""
                {"type":"minecraft:crafting_shapeless","ingredients":["tide:trout"],
                 "result":{"id":"farmersdelight:cod_slice","count":4}}
                """), object(files, "data/matchpatch/recipe/conversions/trout.json"));
        assertEquals(parse("""
                {"fabric:load_conditions":[{"condition":"fabric:all_mods_loaded","values":["matchpatch_disabled_recipe"]}]}
                """), object(files, "data/example/recipe/removed.json"));

        assertThrows(IllegalArgumentException.class, () -> KubeJSExporter.export(snapshot, plan));
        var nonFabric = new RegistrySnapshot("26.2", "neoforge", "c", "2026-12-13T00:00:00Z",
                List.of(), List.of(), Map.of(), List.of());
        var removalOnly = new PatchPlan("26.2", "neoforge", "test", List.of(), List.of(), List.of(), List.of("example:removed"));
        assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(nonFabric, removalOnly));
    }

    private static RegistrySnapshot snapshot(String version, RecipeInfo... recipes) {
        boolean modern = version.equals("1.21.1");
        return new RegistrySnapshot(version, modern ? "neoforge" : "forge", modern ? "c" : "forge",
                "2026-12-06T18:00:00Z", List.of(), List.of(), Map.of(), List.of(recipes));
    }

    private static RecipeInfo recipe(String id, String type, String resultItem, String raw) {
        return new RecipeInfo(id, id.split(":")[0], type, resultItem, 1, List.of(), raw);
    }

    private static PatchPlan.RecipeRewrite rewrite(RecipeInfo recipe, String item, String tag, Integer count) {
        return new PatchPlan.RecipeRewrite(recipe.id(), item, tag, count);
    }

    private static PatchPlan.CustomConversion conversion() {
        return new PatchPlan.CustomConversion("matchpatch:conversions/trout", "tide:trout", "farmersdelight:cod_slice", 4);
    }

    private static JsonObject object(Map<String, String> files, String path) {
        return parse(files.get(path)).getAsJsonObject();
    }

    private static JsonElement parse(String json) {
        return JsonParser.parseString(json);
    }
}
