package dev.lasu.matchpatch.core.export;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
                {"replace":false,"values":["#c:buckets/milk","example:milk"]}
                """), object(files, "data/forge/" + tagDirectory + "/milk.json"));
        assertEquals(parse("""
                {"%s":[{"type":"%s:false"}]}
                """.formatted(key, loader)), object(files, "data/example/" + recipeDirectory + "/cooking/milk.json"));
        String script = KubeJSExporter.export(plan);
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
                    {"item": "minecraft:cod"},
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
                {"replace": false, "values": ["aquaculture:atlantic_cod", "tide:trout"]}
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
                {"replace": false, "values": ["aquaculture:atlantic_cod"]}
                """), object(files, tagPath));
        assertTrue(KubeJSExporter.export(plan).contains("""
                ServerEvents.tags('item', event => {
                  event.add("origins:meat", ["aquaculture:atlantic_cod"]);
                });
                """));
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

    @Test
    void generatesVersionAppropriateKubeJs() {
        String legacy = KubeJSExporter.export(kubeJsPlan("1.20.1", "forge:raw_fishes"));
        String modern = KubeJSExporter.export(kubeJsPlan("1.21.1", "c:foods/raw_fish"));

        assertEquals("kubejs/server_scripts/matchpatch_generated.js", KubeJSExporter.FILENAME);
        assertEquals("""
                // Generated by Match & Patch.

                ServerEvents.tags('item', event => {
                  event.add("forge:raw_fishes", ["tide:trout"]);
                });

                ServerEvents.recipes(event => {
                  event.replaceInput({ id: "farmersdelight:cooking/fish_stew" }, "minecraft:cod", "#forge:raw_fishes");
                  event.shapeless(Item.of("farmersdelight:cod_slice", 4), ["tide:trout"]).id("matchpatch:conversions/trout");
                });
                """, legacy);
        assertTrue(modern.contains("event.add(\"c:foods/raw_fish\", [\"tide:trout\"]);"));
        assertTrue(modern.contains("\"minecraft:cod\", Ingredient.of(\"#c:foods/raw_fish\"));"));
    }

    private static PatchPlan kubeJsPlan(String version, String tag) {
        return new PatchPlan(version, version.equals("1.20.1") ? "forge" : "neoforge", "Match & Patch",
                List.of(new PatchPlan.TagAddition(tag, List.of("tide:trout"))),
                List.of(new PatchPlan.RecipeRewrite("farmersdelight:cooking/fish_stew", "minecraft:cod", tag, null)),
                List.of(conversion()));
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
