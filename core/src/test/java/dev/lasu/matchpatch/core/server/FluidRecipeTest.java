package dev.lasu.matchpatch.core.server;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.analyze.RecipeConditions;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.KubeJSExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.export.PatchPlan.FluidEdit;
import dev.lasu.matchpatch.core.export.PatchPlan.RecipeRewrite;
import dev.lasu.matchpatch.core.model.FluidCatalog;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeJsonIngredients;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class FluidRecipeTest {
    private static final String ID = "pack:tea";
    private static final String TEA = """
            {"type":"create:mixing","heatRequirement":"heated","ingredients":[{"tag":"minecraft:leaves"},
             {"amount":250,"fluid":"minecraft:water","nbt":{}},{"amount":250,"fluidTag":"forge:milk"}],
             "results":[{"amount":500,"fluid":"create:tea"}],"processingTime":40}
            """;
    private static final FluidCatalog FLUIDS = new FluidCatalog(
            Map.of("minecraft:water", "minecraft:water_bucket", "minecraft:lava", "minecraft:lava_bucket",
                    "create:tea", "minecraft:air", "pack:milk", "pack:milk_bucket", "minecraft:empty", "minecraft:air"),
            Map.of("forge:milk", List.of("pack:milk"), "c:water", List.of("minecraft:water"), "c:empty", List.of()));

    @ParameterizedTest
    @CsvSource({"forge,250,500,mB", "fabric,27000,54000,droplets"})
    void preservesNativeAmountsAndSiblingsAcrossBothExportFormats(String loader, int amount, int result, String unit) {
        var source = snapshot(loader, TEA.replace("250", "" + amount).replace("500", "" + result));
        var stacks = RecipeFluids.read(source.recipes().get(0));
        assertEquals(List.of(new RecipeFluids.Stack(1, false, "minecraft:water", amount, true),
                new RecipeFluids.Stack(2, false, "#forge:milk", amount, true),
                new RecipeFluids.Stack(0, true, "create:tea", result, true)), stacks);
        assertEquals("create:tea · " + result + " " + unit, stacks.get(2).describe(loader, "create:mixing"));
        var plan = plan(source,
                edit(new FluidEdit(stacks.get(0), "#c:water", amount + 1)),
                edit(new FluidEdit(stacks.get(1), "pack:milk", amount)),
                edit(new FluidEdit(stacks.get(2), "minecraft:lava", result + 1)),
                new RecipeRewrite(ID, "#minecraft:leaves", "item:minecraft:oak_leaves", null, 0));
        var gson = new Gson();
        assertEquals(plan, gson.fromJson(gson.toJson(plan), PatchPlan.class));
        String path = "data/pack/recipes/tea.json";
        String resource = DatapackExporter.export(source, plan).get(path);
        assertEquals(parse("""
                {"type":"create:mixing","heatRequirement":"heated","ingredients":[{"item":"minecraft:oak_leaves"},
                 {"amount":%d,"fluidTag":"c:water"},{"amount":%d,"fluid":"pack:milk","nbt":{}}],
                 "results":[{"amount":%d,"fluid":"minecraft:lava"}],"processingTime":40}
                """.formatted(amount + 1, amount, result + 1)), parse(resource));
        assertEquals(Map.of("kubejs/" + path, resource), KubeJSExporter.export(source, plan));
    }

    @Test
    void waterTagUsesTheWaterIconEvenWhenAnotherModAddsChocolate() {
        var catalog = new FluidCatalog(Map.of("minecraft:water", "minecraft:water_bucket",
                "create:chocolate", "create:chocolate_bucket", "minecraft:empty", "minecraft:air"),
                Map.of("minecraft:water", List.of("create:chocolate", "minecraft:empty", "minecraft:water")));
        assertEquals("minecraft:water_bucket", catalog.icon("#minecraft:water"));
        assertEquals(List.of("create:chocolate", "minecraft:water"), catalog.members("#minecraft:water"));
    }

    @Test
    void writesNeoForgeTypedSelectorsAndKeepsItemAndFluidOutputsSeparate() {
        var source = snapshot("neoforge", """
                {"type":"create:mixing","ingredients":[{"type":"neoforge:single","fluid":"minecraft:water","amount":10},
                 {"type":"neoforge:tag","tag":"c:water","amount":40}],
                 "results":[{"id":"create:tea","amount":50},{"id":"pack:residue","count":1}]}
                """);
        var stacks = RecipeFluids.read(source.recipes().get(0));
        assertEquals(3, stacks.size());
        var plan = plan(source, edit(new FluidEdit(stacks.get(0), "#c:water", 25)),
                edit(new FluidEdit(stacks.get(1), "minecraft:water", 60)),
                edit(new FluidEdit(stacks.get(2), "minecraft:lava", 85)));
        assertEquals(parse("""
                {"type":"create:mixing","ingredients":[{"type":"neoforge:tag","tag":"c:water","amount":25},
                 {"type":"neoforge:single","fluid":"minecraft:water","amount":60}],
                 "results":[{"id":"minecraft:lava","amount":85},{"id":"pack:residue","count":1}]}
                """), parse(DatapackExporter.export(source, plan).get("data/pack/recipe/tea.json")));
    }

    @Test
    void rejectsStaleSelectorsAmountsWrongRegistryAndDuplicateSlots() {
        var source = snapshot("forge", TEA);
        var water = RecipeFluids.read(source.recipes().get(0)).get(0);
        var change = edit(new FluidEdit(water, "minecraft:lava", 300));
        var plan = plan(source, change);
        assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(source, plan(source, change, change)));
        for (var stale : List.of(TEA.replace("250", "300"), TEA.replace("minecraft:water", "minecraft:lava"),
                TEA.replace("create:mixing", "other:mixing"), TEA.replace("\"nbt\":{}", "\"nbt\":{\"foo\":1}"))) {
            assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(snapshot("forge", stale), plan));
        }
        for (var selector : List.of("#c:empty", "#absent:tag", "minecraft:water_bucket", "minecraft:empty", "absent:id")) {
            var invalid = plan(source, edit(new FluidEdit(water, selector, 1)));
            assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(source, invalid));
        }
        for (long amount : List.of(0L, -1L, 2147483648L)) {
            assertThrows(IllegalArgumentException.class, () -> new FluidEdit(water, "minecraft:water", amount));
        }
        assertThrows(IllegalArgumentException.class, () -> new FluidEdit(0, true, "create:tea", 500, "#c:water", 1));
        assertThrows(IllegalArgumentException.class, () -> new RecipeRewrite(ID, "item:id", null, null, null, change.fluid()));
        assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(snapshot("fabric", TEA), plan));
        var wrongSchema = snapshot("neoforge", TEA);
        assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(wrongSchema, plan(wrongSchema, change)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"fluid\":\"create:potion\",\"amount\":25,\"nbt\":{\"Potion\":\"minecraft:water\"}}",
            "{\"type\":\"neoforge:components\",\"amount\":25,\"fluids\":\"create:potion\",\"components\":{}}",
            "{\"fluid\":\"create:potion\",\"amount\":1.5}",
            "{\"fluid\":\"create:potion\"}",
            "[{\"fluid\":\"create:potion\",\"amount\":25}]"
    })
    void constrainedAndUnusualStacksStayReadOnly(String predicate) {
        var recipe = snapshot("forge", """
                {"type":"create:filling","ingredients":[{"item":"pack:vial"},%s],"results":[{"item":"pack:drink"}]}
                """.formatted(predicate)).recipes().get(0);
        var fluids = RecipeFluids.read(recipe);
        assertEquals(1, fluids.size());
        assertEquals("create:potion", fluids.get(0).selector());
        assertFalse(fluids.get(0).editable());
        assertEquals(1, recipe.ingredients().size());
    }

    @Test
    void readsCustomMachinesWithoutTurningChemicalsAndMetadataIntoItemsOrFluids() {
        var machine = snapshot("forge", """
                {"type":"mekanism:reaction","itemInput":{"ingredient":{"tag":"forge:crops"}},
                "fluidInput":{"amount":1000,"tag":"minecraft:water"},"gasInput":{"amount":1000,"gas":"mod:steam"},
                "output":{"amount":1,"slurry":"mod:salt"},"metadata":{"fluid":"mod:paint","amount":90}}
                """).recipes().get(0);
        assertEquals(List.of(new RecipeFluids.Stack(1, false, "#minecraft:water", 1000, true)), RecipeFluids.read(machine));
        assertEquals("forge:crops", machine.ingredients().get(0).value());
        var refinery = snapshot("forge", """
                {"type":"pneumaticcraft:refinery","input":{"type":"pneumaticcraft:fluid","amount":10,"tag":"forge:oil"},
                 "results":[{"amount":4,"fluid":"pack:diesel"},{"amount":2,"fluid":"pack:lpg"}]}
                """).recipes().get(0);
        assertTrue(refinery.ingredients().isEmpty());
        assertEquals(List.of(new RecipeFluids.Stack(0, false, "#forge:oil", 10, true),
                new RecipeFluids.Stack(0, true, "pack:diesel", 4, true),
                new RecipeFluids.Stack(1, true, "pack:lpg", 2, true)), RecipeFluids.read(refinery));
        var transposer = snapshot("fabric", """
                {"type":"energizedpower:fluid_transposer","fluid":{"Amount":1000,"FluidName":"minecraft:water"},
                 "ingredient":{"item":"minecraft:water_bucket"},"mode":"EMPTYING","output":{"item":"minecraft:bucket"}}
                """).recipes().get(0);
        assertEquals(List.of(new RecipeFluids.Stack(-1, true, "minecraft:water", 1000, false)), RecipeFluids.read(transposer));
    }

    @Test
    void editsMekanismFluidStacksWithoutConvertingTheChemicalRegistry() {
        var source = snapshot("forge", """
                {"type":"mekanism:evaporating","input":{"amount":10,"tag":"minecraft:water"},
                 "output":{"amount":1,"fluid":"mekanism:brine"}}
                """);
        var fluids = new RecipeConditions(source).fluids(source.recipes().get(0));
        var changes = plan(source, edit(new FluidEdit(fluids.get(0), "minecraft:lava", 20)),
                edit(new FluidEdit(fluids.get(1), "minecraft:water", 2)));
        assertEquals(parse("""
                {"type":"mekanism:evaporating","input":{"amount":20,"fluid":"minecraft:lava"},
                 "output":{"amount":2,"fluid":"minecraft:water"}}
                """), DatapackExporter.rewrittenRecipes(source, changes).get(ID));
        var other = snapshot("forge", """
                {"type":"mekanism:separating","input":{"amount":10,"tag":"minecraft:water"},
                 "leftGasOutput":{"amount":1,"gas":"mekanism:oxygen"}}
                """);
        assertEquals(List.of(new RecipeFluids.Stack(0, false, "#minecraft:water", 10, true)),
                RecipeFluids.read(other.recipes().get(0)));
        var separating = plan(other, edit(new FluidEdit(0, false, "#minecraft:water", 10, "minecraft:lava", 20)));
        assertEquals(parse("""
                {"type":"mekanism:separating","input":{"amount":20,"fluid":"minecraft:lava"},
                 "leftGasOutput":{"amount":1,"gas":"mekanism:oxygen"}}
                """), DatapackExporter.rewrittenRecipes(other, separating).get(ID));
        assertThrows(IllegalArgumentException.class, () -> DatapackExporter.rewrittenRecipes(other, changes));
    }

    @ParameterizedTest
    @ValueSource(strings = {"forge", "neoforge"})
    void respectsTypedMachineInputsByproductsAndTheEmptyFluidOutput(String loader) {
        String prefix = "forge".equals(loader) ? "\"type\":\"pneumaticcraft:fluid\"," : "";
        var source = snapshot(loader, """
                {"type":"pneumaticcraft:fluid_mixer","input1":{%s"amount":1000,"fluid":"minecraft:water"},
                 "input2":{%s"amount":1000,"fluid":"minecraft:lava"},"fluid_output":{},
                 "item_output":{"id":"minecraft:obsidian","count":1},"pressure":0.5,"time":40}
                """.formatted(prefix, prefix));
        var grid = UiSyncPayload.recipeGrid(source.recipes().get(0), null, new RecipeConditions(source));
        assertEquals(2, grid.fluids().size());
        assertEquals("minecraft:obsidian", grid.outputItemId());
        assertTrue(grid.inferredOutput());
        assertEquals(false, grid.editableOutput());
        assertFalse(grid.canEditItem(0));
        assertEquals("minecraft:lava", grid.inputFluid(1).selector());
        var changes = plan(source, edit(new FluidEdit(grid.inputFluid(1), "#forge:milk", 1500)));
        var recipe = DatapackExporter.rewrittenRecipes(source, changes).get(ID);
        assertEquals(parse(source.recipes().get(0).rawJson().replace("1000,\"fluid\":\"minecraft:lava\"",
                "1500,\"tag\":\"forge:milk\"")), recipe);
        var reloaded = snapshot(loader, recipe.toString());
        assertEquals(1, ApplyVerification.verify(reloaded, changes).recipeRewrites().confirmed());
    }

    @Test
    void preservesTheItemAlongsideNestedThermoPlantFields() {
        var source = snapshot("neoforge", """
                {"type":"pneumaticcraft:thermo_plant","inputs":{"fluid":{"amount":100,"tag":"c:diesel"},
                 "item":{"tag":"c:dusts/redstone"}},"outputs":{"fluid_output":{"amount":100,"id":"pack:oil"}},
                 "temperature":{"min":373}}
                """);
        var grid = UiSyncPayload.recipeGrid(source.recipes().get(0), null, new RecipeConditions(source));
        assertEquals(List.of("#c:dusts/redstone"), grid.slots3x3().get(0));
        assertEquals("#c:diesel", grid.inputFluid(1).selector());
        assertTrue(grid.canEditItem(0));
        assertFalse(grid.canEditItem(1));
        assertFalse(grid.canEditItem(2));
        var changes = plan(source, edit(new FluidEdit(grid.inputFluid(1), "minecraft:water", 250)),
                edit(new FluidEdit(grid.primaryFluid(), "minecraft:lava", 25)),
                new RecipeRewrite(ID, "#c:dusts/redstone", "item:minecraft:redstone", null, 0));
        var result = DatapackExporter.rewrittenRecipes(source, changes).get(ID);
        assertEquals(parse("""
                {"type":"pneumaticcraft:thermo_plant","inputs":{"fluid":{"amount":250,"fluid":"minecraft:water"},
                 "item":{"item":"minecraft:redstone"}},"outputs":{"fluid_output":{"amount":25,"id":"minecraft:lava"}},
                 "temperature":{"min":373}}
                """), result);
        assertEquals(result, parse(KubeJSExporter.export(source, changes).get("kubejs/data/pack/recipe/tea.json")));
    }

    @Test
    void coalAndCharcoalAreOneAlternativeSlotAndNeverOverwriteTheWaterSlot() {
        String raw = """
                {"type":"mekanism:reaction","duration":900,"fluidInput":{"amount":1000,"tag":"minecraft:water"},
                 "gasInput":{"amount":1000,"gas":"mekanism:oxygen"},"gasOutput":{"amount":1000,"gas":"mekanism:hydrogen"},
                 "itemInput":{"ingredient":[{"tag":"forge:storage_blocks/coal"},{"tag":"forge:storage_blocks/charcoal"}]},
                 "itemOutput":{"count":9,"item":"mekanism:dust_sulfur"}}
                """;
        var source = snapshot("forge", raw);
        var grid = UiSyncPayload.recipeGrid(source.recipes().get(0));
        assertEquals(List.of("#forge:storage_blocks/coal", "#forge:storage_blocks/charcoal"), grid.slots3x3().get(0));
        assertTrue(grid.canEditItem(0));
        assertFalse(grid.canEditItem(1));
        assertTrue(grid.slots3x3().get(1).isEmpty());
        assertEquals("#minecraft:water", grid.inputFluid(1).selector());
        assertEquals(9, grid.outputCount());
        var bulk = plan(source, new RecipeRewrite(ID, "#forge:storage_blocks/coal", "item:minecraft:coal_block", null));
        var recipe = DatapackExporter.rewrittenRecipes(source, bulk).get(ID);
        assertEquals(parse(raw.replace("\"tag\":\"forge:storage_blocks/coal\"", "\"item\":\"minecraft:coal_block\"")), recipe);
    }

    @Test
    void changesAnItemAndFluidTogetherWhilePreservingAmountsAndGasFields() {
        var source = snapshot("forge", """
                {"type":"mekanism:reaction","itemInput":{"amount":2,"ingredient":{"tag":"forge:fuels/bio"}},
                 "fluidInput":{"amount":10,"tag":"minecraft:water"},"gasInput":{"amount":100,"gas":"mekanism:hydrogen"},
                 "gasOutput":{"amount":100,"gas":"mekanism:ethene"},"itemOutput":{"item":"mekanism:substrate"}}
                """);
        var grid = UiSyncPayload.recipeGrid(source.recipes().get(0), null, new RecipeConditions(source));
        assertEquals(List.of("#forge:fuels/bio"), grid.slots3x3().get(0));
        assertEquals(2, grid.inputCount(0));
        assertTrue(grid.canEditItem(0));
        assertFalse(grid.canEditItem(1));
        assertEquals("mekanism:substrate", grid.outputItemId());
        assertEquals(false, grid.editableOutput());
        var changes = plan(source, new RecipeRewrite(ID, "#forge:fuels/bio", "item:minecraft:apple", null, 0),
                edit(new FluidEdit(grid.inputFluid(1), "minecraft:water", 25)));
        var result = DatapackExporter.rewrittenRecipes(source, changes).get(ID);
        assertEquals(parse("""
                {"type":"mekanism:reaction","itemInput":{"amount":2,"ingredient":{"item":"minecraft:apple"}},
                 "fluidInput":{"amount":25,"fluid":"minecraft:water"},"gasInput":{"amount":100,"gas":"mekanism:hydrogen"},
                 "gasOutput":{"amount":100,"gas":"mekanism:ethene"},"itemOutput":{"item":"mekanism:substrate"}}
                """), result);
        assertEquals(2, ApplyVerification.verify(snapshot("forge", result.toString()), changes).recipeRewrites().confirmed());
        assertThrows(IllegalArgumentException.class, () -> DatapackExporter.rewrittenRecipes(source,
                plan(source, new RecipeRewrite(ID, null, null, 5))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mekanism:crushing", "mekanism:enriching"})
    void nestedItemSlotsProtectPredicatesAndNeverAppendToTheWrapper(String type) {
        String raw = """
                {"type":"%s","input":{"amount":8,"ingredient":{"tag":"forge:dusts/wood"}},
                 "output":{"item":"mekanism:dust_charcoal"}}
                """.formatted(type);
        var source = snapshot("forge", raw);
        var live = List.of(new IngredientRef("tag", "forge:dusts/wood", 1));
        assertEquals(8, source.recipes().get(0).ingredients().get(0).count());
        assertEquals(source.recipes().get(0).ingredients(), RecipeJsonIngredients.fallback(live, raw));
        var script = List.of(new IngredientRef("item", "pack:sawdust", 1));
        assertEquals(script, RecipeJsonIngredients.fallback(script, raw));
        var edit = plan(source, new RecipeRewrite(ID, "#forge:dusts/wood", "item:minecraft:stick", null, 0));
        var grid = UiSyncPayload.recipeGrid(source.recipes().get(0));
        assertTrue(grid.canEditItem(0));
        assertEquals(8, grid.inputCount(0));
        assertFalse(grid.canEditItem(1));
        assertEquals(parse(raw.replace("\"tag\":\"forge:dusts/wood\"", "\"item\":\"minecraft:stick\"")),
                DatapackExporter.rewrittenRecipes(source, edit).get(ID));
        for (String guarded : List.of(raw.replace("\"tag\"", "\"custom\":1,\"tag\""),
                raw.replace("\"amount\":8", "\"amount\":0.5"), raw.replace("\"amount\":8", "\"type\":\"pack:predicate\""))) {
            var other = snapshot("forge", guarded);
            assertFalse(UiSyncPayload.recipeGrid(other.recipes().get(0)).canEditItem(0));
            assertThrows(IllegalArgumentException.class, () -> DatapackExporter.rewrittenRecipes(other, edit));
        }
        assertThrows(IllegalArgumentException.class, () -> DatapackExporter.rewrittenRecipes(source,
                plan(source, new RecipeRewrite(ID, null, "item:minecraft:stick", null, 1))));
    }

    @Test
    void neverInventsAnItemFromAGasOrAnUnknownSerializer() {
        for (String json : List.of("""
                {"type":"mekanism:reaction","itemOutput":{"gas":"pack:steam","amount":42}}
                """, """
                {"type":"pack:reactor","itemOutput":{"item":"pack:steam"}}
                """, """
                {"type":"pneumaticcraft:thermo_plant","item_output":{"item":"pack:tea","chance":0.5}}
                """)) {
            var grid = UiSyncPayload.recipeGrid(snapshot("forge", json).recipes().get(0));
            assertEquals("minecraft:air", grid.outputItemId());
            assertFalse(grid.inferredOutput());
            assertEquals(false, grid.editableOutput());
        }
    }

    @Test
    void refineryMatchesTheExactOutputAndKeepsPredicatesReadOnly() {
        var source = snapshot("neoforge", """
                {"type":"pneumaticcraft:refinery","input":{"amount":10,"tag":"c:oil","extra":"predicate"},
                 "outputs":[{"amount":4,"id":"pack:diesel"},{"amount":2,"id":"pack:lpg"}],"temperature":{"min":373}}
                """);
        var fluids = new RecipeConditions(source).fluids(source.recipes().get(0));
        assertFalse(fluids.get(0).editable());
        var input = plan(source, edit(new FluidEdit(fluids.get(0), "minecraft:water", 50)));
        assertThrows(IllegalArgumentException.class, () -> DatapackExporter.rewrittenRecipes(source, input));
        var changes = plan(source, edit(new FluidEdit(fluids.get(2), "minecraft:water", 20)));
        assertEquals(parse(source.recipes().get(0).rawJson().replace("2,\"id\":\"pack:lpg\"", "20,\"id\":\"minecraft:water\"")),
                DatapackExporter.rewrittenRecipes(source, changes).get(ID));
        var mismatch = snapshot("forge", source.recipes().get(0).rawJson());
        assertTrue(new RecipeConditions(mismatch).fluids(mismatch.recipes().get(0)).stream().noneMatch(RecipeFluids.Stack::editable));
    }

    @Test
    void machineOffersSeparateMeasuredFluidsFromCountedItems() {
        var source = snapshot("neoforge", """
                {"type":"pneumaticcraft:amadron","input":{"resource":{"amount":4000,"id":"pack:diesel"}},
                 "output":{"resource":{"count":1,"id":"minecraft:emerald"}}}
                """);
        assertEquals(List.of(new RecipeFluids.Stack(-1, false, "pack:diesel", 4000, false)),
                RecipeFluids.read(source.recipes().get(0)));
    }

    @Test
    void showsTheActiveConditionalBranchAndProtectsTheFluidSlotsFromItemClicks() {
        String conditional = """
                {"type":"forge:conditional","recipes":[
                 {"conditions":[{"type":"forge:false"}],"recipe":%s},
                 {"conditions":[{"type":"forge:true"}],"recipe":%s}]}
                """.formatted(TEA.replace("250", "999"), TEA);
        var source = snapshot("forge", conditional);
        var recipe = source.recipes().get(0);
        var grid = UiSyncPayload.recipeGrid(recipe, null, new RecipeConditions(source));
        assertEquals(grid, PayloadCodec.decodeGzip(PayloadCodec.encodeGzip(grid), UiSyncPayload.RecipeGridInfo.class));
        assertEquals(250, grid.inputFluid(1).amount());
        assertEquals("create:tea", grid.primaryFluid().selector());
        assertEquals(List.of("#minecraft:leaves"), grid.slots3x3().get(0));
        assertTrue(grid.canEditItem(0));
        for (int i = 1; i < 9; i++) assertFalse(grid.canEditItem(i));
        assertEquals(false, grid.editableOutput());
        var plan = plan(source, edit(new FluidEdit(grid.inputFluid(1), "minecraft:lava", 500)));
        var json = DatapackExporter.rewrittenRecipes(source, plan).get(ID);
        assertEquals(parse(TEA.replace("250", "999")), json.getAsJsonArray("recipes").get(0).getAsJsonObject().get("recipe"));
        var reloaded = snapshot("forge", json.toString());
        assertEquals(1, ApplyVerification.verify(reloaded, plan).recipeRewrites().confirmed());
        assertTrue(UiSyncPayload.recipeGrid(recipe).fluids().isEmpty());
    }

    @Test
    void oldSnapshotsAndPayloadsHaveNoFluidRegistryAndMismatchedFormatsAreReadOnly() {
        var gson = new Gson();
        var json = gson.toJsonTree(snapshot("forge", TEA)).getAsJsonObject();
        json.remove("fluids");
        var legacy = gson.fromJson(json, RegistrySnapshot.class);
        assertFalse(legacy.fluids().available());
        var edit = edit(new FluidEdit(1, false, "minecraft:water", 250, "minecraft:lava", 300));
        assertThrows(IllegalArgumentException.class, () -> DatapackExporter.export(legacy, plan(legacy, edit)));
        var mismatch = snapshot("neoforge", TEA);
        var grid = UiSyncPayload.recipeGrid(mismatch.recipes().get(0), null, new RecipeConditions(mismatch));
        assertTrue(grid.fluids().stream().noneMatch(RecipeFluids.Stack::editable));
        var old = gson.toJsonTree(grid).getAsJsonObject();
        old.remove("fluids");
        old.remove("lockedSlots");
        assertTrue(gson.fromJson(old, UiSyncPayload.RecipeGridInfo.class).fluids().isEmpty());
    }

    @Test
    void checksSlotDirectionAndAmountOnReloadAndRestoresLastGoodPack(@TempDir Path game) throws Exception {
        var source = snapshot("forge", TEA);
        var live = new AtomicReference<>(source);
        var path = game.resolve("world/datapacks");
        var file = path.resolve("matchpatch_generated/data/pack/recipes/tea.json");
        var applier = new PersistentPackApplier(game, path, source, pack -> live.get());
        var water = RecipeFluids.read(source.recipes().get(0)).get(0);
        var plan = plan(source, edit(new FluidEdit(water, "#c:water", 350)));
        var correct = DatapackExporter.rewrittenRecipes(source, plan).get(ID).toString();
        for (String stale : List.of(TEA, correct.replace("350", "351"), correct.replace("c:water", "forge:milk"),
                correct.replace("create:mixing", "create:compacting"))) {
            applier.refreshSnapshot(source);
            live.set(snapshot("forge", stale));
            var failure = assertThrows(IllegalStateException.class, () -> applier.apply("datapack", plan));
            assertTrue(failure.getMessage().contains("Fluid input 2"), failure.getMessage());
            assertFalse(Files.exists(file));
            assertNull(applier.state(source).plan());
        }
        applier.refreshSnapshot(source);
        live.set(snapshot("forge", correct));
        assertEquals(1, applier.apply("datapack", plan).verification().recipeRewrites().confirmed());
        var reopened = new PersistentPackApplier(game, path, live.get(), pack -> live.get());
        assertTrue(reopened.apply("datapack", plan).unchanged());
        var retry = plan(source, edit(new FluidEdit(water, "#c:water", 400)));
        assertThrows(IllegalStateException.class, () -> reopened.apply("datapack", retry));
        assertEquals(parse(correct), parse(Files.readString(file)));
        assertEquals(plan, reopened.state(live.get()).plan());
        live.set(source);
        reopened.undo();
        assertFalse(Files.exists(file));
    }

    private static RegistrySnapshot snapshot(String loader, String raw) {
        String type = parse(raw).get("type").getAsString();
        var recipe = new RecipeInfo(ID, "pack", type.equals("forge:conditional") ? "create:mixing" : type, "minecraft:air", 0,
                RecipeJsonIngredients.fallback(List.of(), raw), raw);
        return new RegistrySnapshot("neoforge".equals(loader) ? "1.21.1" : "1.20.1", loader, "c", "",
                List.of(), List.of(), Map.of(), List.of(recipe), List.of(), List.of(), Map.of(), Map.of(), FLUIDS);
    }

    private static RecipeRewrite edit(FluidEdit edit) {
        return new RecipeRewrite(ID, edit);
    }

    private static PatchPlan plan(RegistrySnapshot source, RecipeRewrite... edits) {
        return new PatchPlan(source.mcVersion(), source.loader(), "test", List.of(), List.of(edits), List.of());
    }

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }
}
