package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.FluidCatalog;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class PackDiagnosticsTest {
    private static RegistrySnapshot live(Map<String, List<String>> tags, RecipeInfo... recipes) {
        var items = List.of("a:raw", "a:part", "a:tool", "b:tool", "b:handle", "b:kit").stream()
                .map(id -> new ItemInfo(id, id.substring(0, 1), id, false, 0, 0, false, List.of())).toList();
        return new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), items, tags, List.of(recipes));
    }

    private static RecipeInfo recipe(String id, String input, String output) {
        String kind = input.startsWith("#") ? "tag" : "item";
        String value = input.replace("#", "");
        String json = """
                {"type":"minecraft:crafting_shapeless","ingredients":[{"%s":"%s"}],"result":{"item":"%s"}}
                """.formatted(kind, value, output);
        return new RecipeInfo(id, id.substring(0, 1), "minecraft:crafting_shapeless", output, 1,
                List.of(new IngredientRef(kind, value, 1)), json);
    }

    @Test void tracesTagAlternativesAndCyclesWithoutCallingRawInputsImpossible() {
        var data = live(Map.of("a:outer", List.of("#a:inner"), "a:inner", List.of("a:raw", "a:part")),
                recipe("a:assemble", "#a:outer", "a:part"));
        String text = PackDiagnostics.trace(data, "a:part");
        assertTrue(text.contains("cycle on this route"));
        assertTrue(text.contains("2 alternatives"));
        assertTrue(text.contains("a:raw` — no fixed recipe output"));
        assertTrue(PackDiagnostics.trace(data, "#a:outer").contains("a:assemble"));
        assertThrows(IllegalArgumentException.class, () -> PackDiagnostics.trace(data, "#"));
        assertTrue(PackDiagnostics.trace(data, "a:none").contains("missing from the scanned item registry"));
    }

    @Test void capsTraceDepthAndWideFanout() {
        var all = new ArrayList<RecipeInfo>();
        for (int i = 0; i < 800; i++) all.add(recipe("a:r" + i, "a:part" + i, "a:tool"));
        for (int i = 0; i < 200; i++) all.add(recipe("a:chain" + i, "a:p" + (i + 1), "a:p" + i));
        var data = live(Map.of("a:wide", IntStream.range(0, 80).mapToObj(i -> "a:p" + i).toList()),
                all.toArray(RecipeInfo[]::new));
        assertTrue(PackDiagnostics.trace(data, "a:tool").contains("Trace limit"));
        assertTrue(PackDiagnostics.trace(data, "a:p0").contains("depth limit"));
        assertTrue(PackDiagnostics.trace(data, "#a:wide").contains("72 other members omitted"));
    }

    @Test void distinguishesUnregisteredInputFromNoFixedOutputAndMissingTag() {
        var data = live(Map.of(), recipe("a:first", "a:missing", "a:part"),
                recipe("a:second", "a:part", "a:tool"), recipe("b:third", "a:raw", "b:tool"),
                recipe("b:fourth", "#a:none", null));
        var text = PackDiagnostics.sources(data);
        assertTrue(text.contains("a:missing` — missing from the scanned item registry"));
        assertTrue(text.contains("a:raw` — no fixed recipe output"));
        assertFalse(text.contains("a:part` — no fixed recipe output"));
        assertTrue(text.contains("#a:none` — empty or unresolved"));
    }

    @Test void separatesMissingFluidTagsFromMatchingItemTagsAndShowsUnits() {
        var mix = new RecipeInfo("a:mix", "a", "create:mixing", "a:part", 1, List.of(), """
                {"type":"create:mixing","ingredients":[{"fluidTag":"a:water","amount":250},
                 {"fluid":"minecraft:water","amount":100}],"results":[{"item":"a:part"},{"fluid":"a:brine","amount":50}]}
                """);
        var original = live(Map.of("a:water", List.of("a:raw")), mix);
        assertTrue(PackDiagnostics.sources(original).contains("Fluid registry unavailable"));
        var data = new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), original.items(),
                original.tags(), original.recipes(), List.of(), List.of(), Map.of(), Map.of(),
                new FluidCatalog(Map.of("minecraft:water", "minecraft:water_bucket"), Map.of("a:water", List.of())));
        String report = PackDiagnostics.sources(data);
        assertTrue(report.contains("`a:mix` needs #a:water · 250 mB"));
        assertTrue(report.contains("`a:mix` produces a:brine · 50 mB"));
        assertFalse(report.contains("needs minecraft:water"));
        String trace = PackDiagnostics.trace(data, "a:part");
        assertTrue(trace.contains("Fluid #a:water · 250 mB (missing or empty)"));
        assertTrue(trace.contains("Fluid minecraft:water · 100 mB"));
        assertFalse(trace.contains("No visible inputs"));
        assertFalse(trace.contains("a:brine"));
    }

    @Test void simulatesFluidChangesInFabricUnitsWithoutWritingToTheSource() {
        var mix = new RecipeInfo("a:mix", "a", "create:mixing", "minecraft:air", 0, List.of(), """
                {"type":"create:mixing","ingredients":[{"fluid":"minecraft:water","amount":27000}],
                 "results":[{"fluid":"a:tea","amount":54000}]}
                """);
        var data = new RegistrySnapshot("1.20.1", "fabric", "c", "", List.of(), List.of(), Map.of(),
                List.of(mix), List.of(), List.of(), Map.of(), Map.of(),
                new FluidCatalog(Map.of("minecraft:water", "minecraft:water_bucket", "a:tea", "minecraft:air"),
                        Map.of("c:water", List.of("minecraft:water"))));
        var plan = new PatchPlan("1.20.1", "fabric", "test", List.of(), List.of(
                new PatchPlan.RecipeRewrite("a:mix", new PatchPlan.FluidEdit(0, false, "minecraft:water",
                        27000, "#c:water", 28000)),
                new PatchPlan.RecipeRewrite("a:mix", new PatchPlan.FluidEdit(0, true, "a:tea", 54000, "a:tea", 56000))),
                List.of());
        var report = PackDiagnostics.simulate(data, plan);
        assertTrue(report.contains("Fluid input 1 · minecraft:water 27000 droplets → #c:water 28000 droplets"));
        assertTrue(report.contains("Fluid output 1 · a:tea 54000 droplets → a:tea 56000 droplets"));
        assertFalse(report.contains("Missing item"));
        assertFalse(data.recipes().get(0).rawJson().contains("28000"));
    }

    @Test void traceAggregatesRepeatedSlotsAndSourcesTrackUnproducedTagMembers() {
        var recipe = new RecipeInfo("a:build", "a", "a:custom", "a:tool", 1,
                List.of(new IngredientRef("tag", "a:handles", 1), new IngredientRef("tag", "a:handles", 2)), null);
        var data = live(Map.of("a:handles", List.of("b:handle", "a:raw")), recipe);
        assertTrue(PackDiagnostics.trace(data, "a:tool").contains("3 × `#a:handles`"));
        assertTrue(PackDiagnostics.sources(data).contains("#a:handles` — 2 members, check non-recipe sources"));
    }

    @Test void matrixCountsInteractionsOncePerRecipeAndPairsConflictingNamespaces() {
        var recipe = recipe("a:use", "b:handle", "a:tool");
        var repeated = new RecipeInfo(recipe.id(), recipe.modId(), recipe.type(), recipe.resultItem(), 1,
                List.of(recipe.ingredients().get(0), recipe.ingredients().get(0)), recipe.rawJson());
        var data = live(Map.of(), repeated, recipe("b:use", "b:handle", "b:tool"),
                recipe("b:kit", "a:tool", "b:kit"));
        assertTrue(PackDiagnostics.matrix(data).contains("| `a` | `b` | 1 | 1 | 1 | 1 | `a:use / b:use`"));
    }

    @Test void pairReportShowsOnlySelectedNamespacesAndDoesNotAssumeMissingPairsAreCompatible() {
        var data = live(Map.of(), recipe("a:use", "b:handle", "a:tool"),
                recipe("b:use", "b:handle", "b:tool"), recipe("c:kit", "a:tool", "b:kit"));
        var pair = PackDiagnostics.matrix(data, "b", "a");
        assertEquals(pair, PackDiagnostics.matrix(data, "a", "b"));
        assertTrue(pair.contains("Colliding recipes"));
        assertTrue(pair.contains("Duplicate candidates"));
        assertTrue(pair.contains("`a:use` uses `b:handle`"));
        assertFalse(pair.contains("c:kit"));
        assertTrue(PackDiagnostics.matrix(data, "a", "d").contains("No observed interactions"));
        assertThrows(IllegalArgumentException.class, () -> PackDiagnostics.matrix(data, "a", "a"));
    }

    @Test void simulationPredictsNestedTagCollisionsAndDownstreamConsumers() {
        var data = live(Map.of("a:outer", List.of("#a:inner"), "a:inner", List.of("a:raw")),
                recipe("a:build", "#a:outer", "a:tool"), recipe("b:build", "b:handle", "b:tool"),
                recipe("b:finish", "a:tool", "b:kit"));
        var plan = new PatchPlan("1.20.1", "forge", "test",
                List.of(new PatchPlan.TagAddition("a:inner", List.of("b:handle", "b:missing"))), List.of(), List.of());
        var text = PackDiagnostics.simulate(data, plan);
        assertTrue(text.contains("1 new pair"));
        assertTrue(text.contains("1 → 2 members"));
        assertTrue(text.contains("Missing item `b:missing`"));
        assertTrue(text.contains("a:build` via `#a:outer"));
        assertTrue(text.contains("b:finish` via `a:tool"));
        assertEquals(List.of("a:raw"), data.tags().get("a:inner"));
    }

    @Test void followsFluidOutputsThroughTagsAndItemsWithoutCrossingRegistries() {
        var brew = new RecipeInfo("a:brew", "a", "create:mixing", "minecraft:air", 0, List.of(), """
                {"type":"create:mixing","ingredients":[{"fluid":"minecraft:water","amount":250}],
                 "results":[{"fluid":"a:raw","amount":250}]}
                """);
        var fill = new RecipeInfo("a:fill", "a", "create:filling", "a:part", 1, List.of(), """
                {"type":"create:filling","ingredients":[{"item":"a:vial"},{"fluidTag":"c:drinks","amount":250}],
                 "results":[{"item":"a:part"}]}
                """);
        var empty = new RecipeInfo("a:empty", "a", "create:emptying", "minecraft:air", 0,
                List.of(new IngredientRef("item", "a:part", 1)), """
                {"type":"create:emptying","ingredients":[{"item":"a:part"}],
                 "results":[{"fluid":"a:raw","amount":100}]}
                """);
        var syrup = new RecipeInfo("b:uses_syrup", "b", "create:mixing", "b:tool", 1, List.of(), """
                {"type":"create:mixing","ingredients":[{"fluid":"b:syrup","amount":50}],
                 "results":[{"item":"b:tool"}]}
                """);
        var catalog = new FluidCatalog(Map.of("a:raw", "minecraft:air", "b:syrup", "minecraft:air",
                "minecraft:water", "minecraft:water_bucket"), Map.of("c:drinks", List.of("a:raw")));
        var itemOnly = recipe("b:unrelated", "a:raw", "b:handle");
        var finish = recipe("a:finish", "a:part", "a:tool");
        var data = new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), List.of(), Map.of(),
                List.of(brew, fill, finish, syrup, itemOnly, empty), List.of(), List.of(), Map.of(), Map.of(), catalog);
        var edit = new PatchPlan.RecipeRewrite("a:brew", new PatchPlan.FluidEdit(0, true,
                "a:raw", 250, "b:syrup", 100));
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(edit), List.of());
        var text = PackDiagnostics.simulate(data, plan);
        assertTrue(text.contains("`a:fill` via fluid `#c:drinks`"), text);
        assertTrue(text.contains("`a:finish` via `a:part`"));
        assertTrue(text.contains("`b:uses_syrup` via fluid `b:syrup`"));
        assertTrue(text.contains("4 other recipes"));
        assertFalse(text.contains("b:unrelated"));
        assertFalse(text.contains("Last visible recipe for fluid"));
        var remove = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(edit), List.of(), List.of("a:empty"));
        assertTrue(PackDiagnostics.simulate(data, remove).contains("Last visible recipe for fluid `a:raw` removed"));
        var fromItem = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(), List.of(), List.of("a:fill"));
        var reverse = PackDiagnostics.simulate(data, fromItem);
        assertTrue(reverse.contains("`a:empty` via `a:part`"));
        assertFalse(reverse.contains("b:unrelated"));
    }

    @Test void disabledLastProducerWarnsUnlessReplacedByAnotherRecipe() {
        var data = live(Map.of("a:tools", List.of("a:tool")), recipe("a:build", "a:raw", "a:tool"),
                recipe("b:finish", "#a:tools", "b:kit"));
        var removed = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(), List.of(), List.of("a:build"));
        String text = PackDiagnostics.simulate(data, removed);
        assertTrue(text.contains("Last fixed recipe for `a:tool` removed"));
        assertTrue(text.contains("b:finish` via `#a:tools"));
        var restored = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(),
                List.of(new PatchPlan.CustomConversion("a:new", "a:raw", "a:tool", 1)), List.of("a:build"));
        assertFalse(PackDiagnostics.simulate(data, restored).contains("Last fixed"));
    }

    @Test void checksRewriteTargetsAndRejectsMismatchedDrafts() {
        var data = live(Map.of(), recipe("a:build", "a:raw", "a:tool"));
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(),
                List.of(new PatchPlan.RecipeRewrite("a:build", "a:raw", "#a:ghost", 3)), List.of());
        var text = PackDiagnostics.simulate(data, plan);
        assertTrue(text.contains("output 1 → 3"));
        assertTrue(text.contains("Unresolved or empty `#a:ghost`"));
        assertThrows(IllegalArgumentException.class, () -> PackDiagnostics.simulate(data, null));
        assertThrows(IllegalArgumentException.class, () -> PackDiagnostics.simulate(data,
                new PatchPlan("1.20.1", "fabric", "test", List.of(), List.of(), List.of())));
    }
}
