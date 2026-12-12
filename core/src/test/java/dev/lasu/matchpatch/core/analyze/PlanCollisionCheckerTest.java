package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.export.KubeJSExporter;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanCollisionCheckerTest {
    private static final String SHAPELESS = "minecraft:crafting_shapeless";

    @Test
    void addsDirectItemsAndResolvesNestedTagReferencesAcrossAdditions() {
        var snapshot = snapshot(Map.of("test:outer", List.of("#test:middle"), "test:middle", List.of("test:pear")),
                recipe("a", "tag", "test:outer"), recipe("b", "item", "test:apple"));
        var plan = plan(List.of(
                new PatchPlan.TagAddition("#test:middle", List.of("#test:inner")),
                new PatchPlan.TagAddition("test:inner", List.of("test:apple"))), List.of());

        var findings = PlanCollisionChecker.check(snapshot, plan);
        assertEquals(List.of("collision:test:a|test:b"), ids(findings));
        assertEquals("test:apple", findings.get(0).conflictingInput());
        assertEquals(List.of("test:pear"), snapshot.tags().get("test:middle"));
        assertTrue(RecipeCollisionDetector.detect(snapshot).isEmpty());

        var direct = plan(List.of(new PatchPlan.TagAddition("test:outer", List.of("test:apple"))), List.of());
        assertEquals(ids(findings), ids(PlanCollisionChecker.check(snapshot, direct)));
    }

    @Test
    void checksOriginalMembersRestoredThroughNestedTagRepairs() {
        var base = snapshot(Map.of(), recipe("a", "tag", "test:fruit"), recipe("b", "item", "test:apple"));
        var snapshot = new RegistrySnapshot(base.mcVersion(), base.loader(), base.tagNamespace(), "",
                base.mods(), base.items(), base.tags(), base.recipes(), List.of(), List.of(),
                Map.of("test:fruit", List.of("#test:broken"), "test:broken", List.of("test:apple", "test:missing")));
        var plan = plan(List.of(new PatchPlan.TagAddition("test:fruit", List.of("test:pear"))), List.of());

        assertTrue(RecipeCollisionDetector.detect(snapshot).isEmpty());
        assertEquals(List.of("collision:test:a|test:b"), ids(PlanCollisionChecker.check(snapshot, plan)));
        var kubejs = KubeJSExporter.export(snapshot, plan);
        assertTrue(kubejs.containsKey("kubejs/data/test/tags/items/broken.json"));
        assertTrue(kubejs.containsKey("kubejs/data/test/tags/items/fruit.json"));
    }

    @Test
    void keepsExistingMembershipAndOnlyReportsNewRecipePairs() {
        var snapshot = snapshot(Map.of("test:fruit", List.of("test:pear")),
                recipe("a", "tag", "test:fruit"), recipe("b", "tag", "test:fruit"),
                recipe("c", "item", "test:apple"));
        var plan = plan(List.of(new PatchPlan.TagAddition("test:fruit", List.of("test:apple"))), List.of());
        assertEquals(List.of("collision:test:a|test:b"), ids(RecipeCollisionDetector.detect(snapshot)));
        assertEquals(List.of("collision:test:a|test:c", "collision:test:b|test:c"),
                ids(PlanCollisionChecker.check(snapshot, plan)));
        assertTrue(PlanCollisionChecker.check(snapshot, plan(List.of(), List.of())).isEmpty());
    }

    @Test
    void simulatesMultipleRewritesAndRemovalsWithRemovalTakingPrecedence() {
        var original = new RecipeInfo("test:a", "test", SHAPELESS, "test:result_a", 1, List.of(),
                """
                {"type":"minecraft:crafting_shapeless","ingredients":[{"item":"test:pear"},{"item":"test:plum"}],
                 "result":{"item":"test:result_a"}}
                """);
        var other = new RecipeInfo("test:b", "test", SHAPELESS, "test:result_b", 1, List.of(),
                """
                {"type":"minecraft:crafting_shapeless","ingredients":[{"item":"test:apple"},{"item":"test:plum"}],
                 "result":{"item":"test:result_b"}}
                """);
        var snapshot = snapshot(Map.of("test:fruit", List.of("test:apple"), "test:plums", List.of("test:plum")),
                original, other);
        var rewrites = List.of(new PatchPlan.RecipeRewrite("test:a", "test:pear", "#test:fruit", 2),
                new PatchPlan.RecipeRewrite("test:a", "test:plum", "test:plums", null));
        assertEquals(List.of("collision:test:a|test:b"), ids(PlanCollisionChecker.check(snapshot, plan(List.of(), rewrites))));
        assertTrue(PlanCollisionChecker.check(snapshot,
                new PatchPlan("1.20.1", "forge", "test", List.of(), rewrites, List.of(), List.of("test:b"))).isEmpty());
        assertTrue(PlanCollisionChecker.check(snapshot,
                new PatchPlan("1.20.1", "forge", "test", List.of(),
                        List.of(new PatchPlan.RecipeRewrite("test:a", "test:pear", null, null)),
                        List.of(), List.of("test:a"))).isEmpty());
        assertTrue(snapshot.recipes().get(0).rawJson().contains("test:pear"));
    }

    @Test
    void usesItemTagsAndCombinedRewritesToDetectCollisionsOnNeoForge() {
        var original = snapshot(Map.of(), recipe("a", "item", "test:pear"), recipe("b", "item", "test:apple"));
        var items = original.items().stream().map(item -> item.id().equals("test:apple")
                ? new ItemInfo(item.id(), item.modId(), item.displayName(), false, 0, 0, false, List.of("test:apples"))
                : item).toList();
        var snapshot = new RegistrySnapshot("1.21.1", "neoforge", "c", "", List.of(), items, Map.of(), original.recipes());
        var plan = new PatchPlan("1.21.1", "neoforge", "test",
                List.of(new PatchPlan.TagAddition("test:fruit", List.of("#test:apples"))),
                List.of(new PatchPlan.RecipeRewrite("test:a", "test:pear", "test:fruit", null)), List.of());
        assertEquals(List.of("collision:test:a|test:b"), ids(PlanCollisionChecker.check(snapshot, plan)));
    }

    @Test
    void checksConversionsWithoutOtherAdditionsAndRespectsRemovedRecipes() {
        var snapshot = snapshot(Map.of(), recipe("a", "item", "test:apple"));
        var conversions = List.of(new PatchPlan.CustomConversion("test:conversion", "test:apple", "test:result_b", 1));
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(), conversions);
        assertEquals(List.of("collision:test:a|test:conversion"), ids(PlanCollisionChecker.check(snapshot, plan)));

        var withRemoval = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(), conversions, List.of("test:a"));
        assertTrue(PlanCollisionChecker.check(snapshot, withRemoval).isEmpty());
    }

    @Test
    void checksSynthetic26_2PlanWithStringConversionsAndRewrites() {
        var items = List.of("apple", "pear", "result_a", "result_b").stream()
                .map(name -> new ItemInfo("test:" + name, "test", name, false, 0, 0, false, List.of())).toList();
        var recipeA = new RecipeInfo("test:a", "test", SHAPELESS, "test:result_a", 1, List.of(), """
                {"type":"minecraft:crafting_shapeless","ingredients":["test:pear"],"result":{"id":"test:result_a","count":1}}
                """);
        var recipeB = new RecipeInfo("test:b", "test", SHAPELESS, "test:result_b", 1, List.of(), """
                {"type":"minecraft:crafting_shapeless","ingredients":["test:apple"],"result":{"id":"test:result_b","count":1}}
                """);
        var snapshot = new RegistrySnapshot("26.2", "fabric", "c", "", List.of(), items,
                Map.of("c:fruits", List.of("test:apple")), List.of(recipeA, recipeB));

        var conversionPlan = new PatchPlan("26.2", "fabric", "test", List.of(), List.of(),
                List.of(new PatchPlan.CustomConversion("test:convert", "test:apple", "test:result_a", 1)));
        assertEquals(List.of("collision:test:b|test:convert"), ids(PlanCollisionChecker.check(snapshot, conversionPlan)));

        var rewritePlan = new PatchPlan("26.2", "fabric", "test", List.of(),
                List.of(new PatchPlan.RecipeRewrite("test:a", "test:pear", "#c:fruits", null)), List.of());
        assertEquals(List.of("collision:test:a|test:b"), ids(PlanCollisionChecker.check(snapshot, rewritePlan)));
    }

    private static RegistrySnapshot snapshot(Map<String, List<String>> tags, RecipeInfo... recipes) {
        var items = List.of("apple", "pear", "plum", "result_a", "result_b", "result_c").stream()
                .map(name -> new ItemInfo("test:" + name, "test", name, false, 0, 0, false, List.of())).toList();
        return new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), items, tags, List.of(recipes));
    }

    private static RecipeInfo recipe(String name, String selector, String value) {
        String result = "test:result_" + name;
        return new RecipeInfo("test:" + name, "test", SHAPELESS, result, 1, List.of(),
                """
                {"type":"minecraft:crafting_shapeless","ingredients":[{"%s":"%s"}],"result":{"item":"%s"}}
                """.formatted(selector, value, result));
    }

    private static PatchPlan plan(List<PatchPlan.TagAddition> additions, List<PatchPlan.RecipeRewrite> rewrites) {
        return new PatchPlan("1.20.1", "forge", "test", additions, rewrites, List.of());
    }

    private static List<String> ids(List<RecipeCollisionFinding> findings) {
        return findings.stream().map(RecipeCollisionFinding::id).toList();
    }
}
