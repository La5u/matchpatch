package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class GapAnalyzerTest {
    @Test
    void fabricConditionsKeepDuplicateAndVanillaSuggestionsReviewOnly() {
        var items = List.of(item("radio:copper_wire", "Copper Wire", false),
                item("other:copper_wire", "Copper Wire", false),
                food("bountifulfares:elderberries", "Elderberries", 3),
                food("minecraft:sweet_berries", "Sweet Berries", 2),
                item("radio:snack", "Snack", false));
        var recipe = new RecipeInfo("radio:snack", "radio", "minecraft:crafting_shapeless", "radio:snack", 1,
                List.of(new IngredientRef("item", "radio:copper_wire", 1),
                        new IngredientRef("item", "minecraft:sweet_berries", 1)), """
                {"fabric:load_conditions":[{"condition":"radio:items_enabled"}],
                 "type":"minecraft:crafting_shapeless","ingredients":[{"item":"radio:copper_wire"},
                 {"item":"minecraft:sweet_berries"}],"result":{"item":"radio:snack"}}
                """);
        var live = new RegistrySnapshot("1.20.1", "fabric", "c", "", List.of(), items, Map.of(), List.of(recipe));
        var findings = GapAnalyzer.analyze(live).hardcodedRecipes();
        assertEquals(2, findings.size());
        assertTrue(findings.stream().allMatch(f -> !f.rewritable() && f.reason().contains("load conditions")));
    }

    @Test
    void addingOneNuggetMustNotMakeTwoCopperChainsCraftFromTheSameGrid() {
        var items = List.of(item("clutter:copper_nugget", "Copper Nugget", false, "c:copper_nuggets"),
                item("minecraft:copper_nugget", "Copper Nugget", false, "c:nuggets/copper"),
                item("minecraft:copper_ingot", "Copper Ingot", false, "c:ingots/copper"),
                item("minecraft:copper_chain", "Copper Chain", true), item("clutter:copper_chain", "Copper Chain", true));
        var live = snapshot("c", items, Map.of(), List.of(
                chain("clutter", "c:copper_nuggets", "tag", "c:ingots/copper"),
                chain("minecraft", "c:nuggets/copper", "item", "minecraft:copper_ingot")));
        assertTrue(UntaggedLookalikeDetector.detect(live).stream()
                .anyMatch(f -> f.itemId().equals("clutter:copper_nugget")));
        assertFalse(GapAnalyzer.analyze(live).untaggedLookalikes().stream()
                .anyMatch(f -> f.itemId().equals("clutter:copper_nugget")));
    }

    private static RecipeInfo chain(String mod, String nuggets, String kind, String ingot) {
        String id = mod + ":copper_chain";
        return new RecipeInfo(id, mod, "minecraft:crafting_shaped", id, 1,
                List.of(new IngredientRef("tag", nuggets, 2), new IngredientRef(kind, ingot, 1)), """
                {"type":"minecraft:crafting_shaped","pattern":["N","I","N"],
                 "key":{"N":{"tag":"%s"},"I":{"%s":"%s"}},"result":{"id":"%s"}}
                """.formatted(nuggets, kind, ingot, id));
    }

    @Test
    void combinedBulkSelectionKeepsTwoCandyFlavorsDistinct() {
        var items = List.of(food("bountifulfares:elderberries", "Elderberries", 3),
                food("minecraft:sweet_berries", "Sweet Berries", 2),
                item("minecraft:sugar", "Sugar", false),
                food("bountifulfares:bitter_candy", "Bitter Candy", 2),
                food("bountifulfares:piquant_candy", "Piquant Candy", 2));
        var live = new RegistrySnapshot("1.20.1", "fabric", "c", "", List.of(), items, Map.of(),
                List.of(candy("bitter", "bountifulfares:elderberries"), candy("piquant", "minecraft:sweet_berries")));
        assertTrue(HardcodedVanillaDetector.detect(live).stream()
                .anyMatch(f -> f.recipeId().equals("bountifulfares:piquant_candy")));
        var report = GapAnalyzer.analyze(live);
        assertTrue(report.untaggedLookalikes().stream().anyMatch(f -> f.itemId().equals("bountifulfares:elderberries")));
        assertFalse(report.hardcodedRecipes().stream().anyMatch(f -> f.recipeId().equals("bountifulfares:piquant_candy")));
    }

    private static RecipeInfo candy(String flavor, String berry) {
        String id = "bountifulfares:" + flavor + "_candy";
        return new RecipeInfo(id, "bountifulfares", "minecraft:crafting_shapeless", id, 1,
                List.of(new IngredientRef("item", berry, 1), new IngredientRef("item", "minecraft:sugar", 1)), """
                {"type":"minecraft:crafting_shapeless","ingredients":[{"item":"%s"},{"item":"minecraft:sugar"}],
                 "result":{"item":"%s"}}
                """.formatted(berry, id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"forge", "c"})
    void detectsAllIngredientCategoriesUsingVersionedTags(String namespace) {
        List<ItemInfo> items = List.of(
                food("fish:atlantic_cod", "Atlantic Cod", 2, "minecraft:fishes"),
                food("fish:roasted_trout", "Roasted Trout", 6),
                item("forest:glowshroom", "Glowshroom", true),
                item("farm:wheat_flour", "Wheat Flour", false),
                item("farm:sea_salt", "Sea Salt", false),
                item("farm:milk_bucket", "Milk Bucket", false),
                food("farm:blueberries", "Blueberries", 2),
                food("farm:gouda", "Gouda", 4),
                item("farm:pizza_dough", "Pizza Dough", false),
                item("forest:redwood_planks", "Redwood Planks", true),
                item("forest:redwood_log", "Redwood Log", true),
                food("hunt:venison", "Venison", 3),
                food("farm:green_onion", "Green Onion", 1),
                food("farm:blood_orange", "Blood Orange", 2)
        );
        List<String> expected = "forge".equals(namespace)
                ? List.of("forge:raw_fishes", "forge:cooked_fishes", "forge:mushrooms", "forge:flour",
                        "forge:salt", "forge:milk", "forge:berries", "forge:cheese", "forge:dough",
                        "minecraft:planks", "minecraft:logs", "forge:raw_meat", "forge:vegetables", "forge:fruits")
                : List.of("c:foods/raw_fish", "c:foods/cooked_fish", "c:mushrooms", "c:flours", "c:salt",
                        "c:drinks/milk", "c:foods/berry", "c:foods/cheese", "c:foods/dough", "minecraft:planks",
                        "minecraft:logs", "c:foods/raw_meat", "c:foods/vegetable", "c:foods/fruit");
        var findings = by(UntaggedLookalikeDetector.detect(snapshot(namespace, items, Map.of(), List.of())),
                UntaggedFinding::itemId);
        assertEquals(items.size(), findings.size());
        for (int i = 0; i < items.size(); i++) {
            assertEquals(expected.get(i), findings.get(items.get(i).id()).suggestedTag(), items.get(i).id());
        }
        var cod = findings.get("fish:atlantic_cod");
        assertEquals("raw_fish", cod.category());
        assertEquals("untagged:fish:atlantic_cod->" + expected.get(0), cod.id());
        assertEquals(List.of("minecraft:fishes"), cod.existingTags());
        assertEquals(2, cod.nutrition());
        assertTrue(cod.isFood());
        assertTrue(cod.confidence() > 0.9);
    }

    @Test
    void ignoresPreparedDishesToolsContainersAndFullyTaggedItems() {
        var items = List.of(
                food("fish:cod_spawn_egg", "Cod Spawn Egg", 3),
                food("fish:cod_bucket", "Cod Bucket", 3),
                item("fish:rainbow_trout", "Rainbow Trout", false),
                food("fish:fish_soup", "Fish Soup", 6),
                food("fish:fish_stew", "Fish Stew", 6),
                food("fish:salmon_sandwich", "Salmon Sandwich", 7),
                food("fish:cod_pie", "Cod Pie", 7),
                food("fish:salmon_slice", "Salmon Slice", 1, "forge:raw_fishes/salmon"),
                food("fish:trout", "Trout", 2, "forge:raw_fishes"),
                food("farm:strawberry_tart", "Strawberry Tart", 5),
                food("farm:fried_potato", "Fried Potato", 4),
                food("farm:apple_potion", "Apple Potion", 2),
                item("farm:wheat_flour_crate", "Wheat Flour Crate", true),
                item("farm:cheese_block", "Cheese Block", true),
                item("farm:salt_block", "Salt Block", true),
                item("farm:cheese_sword", "Cheese Sword", false),
                item("farm:cheese_armor", "Cheese Armor", false),
                item("hunt:bear_tooth", "Bear Tooth", false),
                food("hunt:cooked_venison", "Cooked Venison", 8),
                item("forest:mushroom_block", "Mushroom Block", true),
                item("forest:redwood_planks", "Redwood Planks", true),
                food("minecraft:cod", "Cod", 2, "minecraft:fishes")
        );
        var tags = Map.of(
                "forge:raw_fishes", List.of("#forge:raw_fishes/salmon"),
                "forge:raw_fishes/salmon", List.of("#forge:raw_fishes"),
                "minecraft:planks", List.of("forest:redwood_planks")
        );
        assertEquals(List.of(), UntaggedLookalikeDetector.detect(snapshot("forge", items, tags, List.of())));
    }

    @Test
    void recognizesUnfamiliarItemNamesFromTagsAndExplicitFishPreparation() {
        var items = List.of(
                item("fish:arctic_char", "Arctic Char", false),
                food("fish:grilled_arctic_char", "Grilled Arctic Char", 4, "minecraft:fishes"),
                item("other:exotic_staple", "Exotic Staple", false, "c:foods/vegetable/root")
        );
        var tags = Map.of("minecraft:fishes", List.of("fish:arctic_char"));
        var findings = by(UntaggedLookalikeDetector.detect(snapshot("c", items, tags, List.of())),
                UntaggedFinding::itemId);
        assertEquals("raw_fish", findings.get("fish:arctic_char").category());
        assertEquals("cooked_fish", findings.get("fish:grilled_arctic_char").category());
        assertEquals("vegetable", findings.get("other:exotic_staple").category());
    }

    @ParameterizedTest
    @ValueSource(strings = {"forge", "c"})
    void findsHardcodedSlotsOnlyWhenModdedSubstitutesExist(String namespace) {
        var items = List.of(
                food("fish:trout", "Trout", 2),
                item("forest:morel", "Morel", true),
                item("farm:milk_bottle", "Milk Bottle", false),
                item("farm:wheat", "Wheat", false),
                item("forest:redwood_planks", "Redwood Planks", true, "minecraft:planks"),
                item("farm:duck_egg", "Duck Egg", false),
                food("farm:turnip", "Turnip", 1),
                food("farm:pear", "Pear", 2)
        );
        var tags = Map.of(namespace + ":sugar", List.of("other:sugar"));
        var mixedRecipe = recipe("kitchen:mixed_recipe", "minecraft:cod", "minecraft:cod", "minecraft:salmon",
                "minecraft:brown_mushroom", "minecraft:red_mushroom", "minecraft:milk_bucket", "minecraft:wheat",
                "minecraft:oak_planks", "minecraft:egg", "minecraft:carrot", "minecraft:potato",
                "minecraft:apple", "minecraft:sugar", "minecraft:beef", "minecraft:diamond");
        var ignoredVanilla = recipe("minecraft:mixed_recipe", "minecraft:cod");
        var flexibleRecipe = new RecipeInfo("kitchen:flexible_recipe", "kitchen", "kitchen:cooking",
                "kitchen:meal", 1, List.of(new IngredientRef("tag", "minecraft:cod", 1)), "{}");
        var findings = HardcodedVanillaDetector.detect(
                snapshot(namespace, items, tags, List.of(mixedRecipe, ignoredVanilla, flexibleRecipe)));
        assertEquals(12, findings.size());
        assertTrue(findings.stream().allMatch(finding -> finding.recipeId().equals(mixedRecipe.id())));
        var cod = by(findings, HardcodedRecipeFinding::hardcodedItem).get("minecraft:cod");
        assertEquals("hardcoded:kitchen:mixed_recipe:minecraft:cod", cod.id());
        assertEquals("kitchen:cooking", cod.recipeType());
        assertEquals("kitchen:meal", cod.resultItem());
        assertEquals(2, cod.resultCount());
        assertEquals(namespace.equals("c") ? "c:foods/raw_fish" : "forge:raw_fishes", cod.suggestedTag());
    }

    @Test
    void vanillaOnlyTagsAndUnrelatedModdedItemsDoNotCreateHardcodedFindings() {
        var snapshot = snapshot("forge", List.of(food("hunt:venison", "Venison", 3)),
                Map.of("forge:raw_fishes", List.of("minecraft:cod", "minecraft:salmon")),
                List.of(recipe("kitchen:supper", "minecraft:cod")));
        assertTrue(HardcodedVanillaDetector.detect(snapshot).isEmpty());
    }

    @Test
    void groupsNormalizedNamesAcrossModsUnlessTheyAlreadyShareASpecificTag() {
        var items = List.of(
                item("mill:wheat_flour", "Wheat Flour", false, "forge:foods"),
                item("bakery:flour", " FLOUR ", false),
                item("farm:maize", "MAIZE", false),
                item("mill:corn", "Corn", false),
                item("farm:red_onion", "Onion", false, "forge:crops/onion"),
                item("mill:onion", "Onion", false),
                item("farm:soft_cheese", "Cheese", false),
                item("farm:hard_cheese", "Cheese", false),
                item("mill:rice_flour", "Rice Flour", false),
                item("minecraft:salt", "Salt", false),
                item("mill:salt", "Salt", false)
        );
        var tags = Map.of("forge:foods", List.of("bakery:flour"), "forge:crops/onion", List.of("mill:onion"));
        var duplicates = DuplicateNameDetector.detect(snapshot("forge", items, tags, List.of()));
        assertEquals(List.of("corn", "flour"), duplicates.stream().map(DuplicateGroup::normalizedName).toList());
        var flour = duplicates.get(1);
        assertEquals("dup:flour", flour.id());
        assertEquals("forge:flour", flour.suggestedTag());
        assertEquals(List.of("bakery:flour", "mill:wheat_flour"),
                flour.items().stream().map(DuplicateGroup.Item::id).toList());
        assertEquals(List.of("forge:foods"), flour.sharedTags());
    }

    @Test
    void buildsWoodCoverageWithoutConfusingOakAndDarkOak() {
        var items = List.of(
                item("minecraft:oak_planks", "Oak Planks", true),
                item("minecraft:dark_oak_planks", "Dark Oak Planks", true),
                item("trees:mahogany_boards", "Mahogany Boards", true),
                item("trees:willow_planks", "Willow Planks", true),
                item("trees:willow_fence", "Willow Fence", true),
                item("trees:willow_fence_gate", "Willow Fence Gate", true),
                item("trees:willow_door", "Willow Door", true),
                item("decor:dark_oak_chair", "Dark Oak Lounge Chair", true),
                item("decor:dark_oak_shelf", "Dark Oak Shelf", true),
                item("decor:oak_cabinet", "Oak Cabinet", true),
                item("decor:mahogany_boards_stool", "Mahogany Stool", true),
                item("art:dark_oak_painting", "Dark Oak Painting", true),
                item("art:mahogany_boards_chair", "Mahogany Chair", true)
        );
        var result = WoodMatrixDetector.detect(snapshot("forge", items,
                Map.of("minecraft:planks", List.of("trees:mahogany_boards")), List.of()));
        assertEquals(List.of(new WoodMatrix.DecorMod("decor", "Furniture Makers"),
                new WoodMatrix.DecorMod("trees", "trees")), result.decorMods());
        assertEquals(Map.of(
                "minecraft:oak", Map.of("decor", 1, "trees", 0),
                "minecraft:dark_oak", Map.of("decor", 2, "trees", 0),
                "trees:mahogany_boards", Map.of("decor", 1, "trees", 0),
                "trees:willow", Map.of("decor", 0, "trees", 3)
        ), result.coverage());
        assertTrue(result.woodSets().contains(
                new WoodMatrix.WoodSet("trees:mahogany_boards", "trees", "Mahogany Boards", "trees:mahogany_boards")));
    }

    @Test
    void summaryCountsAllDetectorsAndHealthyEmptySnapshotScoresOneHundred() {
        var items = List.of(
                food("fish:trout", "Trout", 2),
                food("market:trout", "Trout", 2),
                item("minecraft:oak_planks", "Oak Planks", true),
                item("trees:willow_planks", "Willow Planks", true, "minecraft:planks"),
                item("decor:oak_chair", "Oak Chair", true),
                item("decor:oak_table", "Oak Table", true)
        );
        var snapshot = snapshot("forge", items, Map.of(), List.of(recipe("kitchen:supper", "minecraft:cod")));
        var summary = GapAnalyzer.analyze(snapshot).summary();
        assertEquals(1, summary.modsScanned());
        assertEquals(items.size(), summary.itemsScanned());
        assertEquals(1, summary.recipesScanned());
        assertEquals(2, summary.untaggedCount());
        assertEquals(1, summary.hardcodedRecipeCount());
        assertEquals(1, summary.duplicateGroupCount());
        assertEquals(1, summary.woodGapCount());
        assertTrue(summary.healthScore() >= 0 && summary.healthScore() < 100);
        assertEquals(100, GapAnalyzer.analyze(snapshot("c", List.of(), Map.of(), List.of())).summary().healthScore());
    }

    @Test
    void bridgeOnlyPlanDisablesUnsafeBridgePreservesDiagnosticAndKeepsSafeBridges() {
        var items = List.of(
                item("alexsmobs:emu_egg", "Emu Egg", false, "forge:eggs"),
                food("alexsmobs:boiled_emu_egg", "Boiled Emu Egg", 4),
                item("minecraft:egg", "Egg", false, "forge:eggs"),
                food("naturalist:cooked_egg", "Cooked Egg", 4),
                item("minecraft:cobblestone", "Cobblestone", true, "forge:cobblestone"),
                item("test:wall", "Wall", true));
        var recipes = List.of(
                cooking("alexsmobs:boiled_emu_egg", "minecraft:smelting", "item", "alexsmobs:emu_egg", "alexsmobs:boiled_emu_egg"),
                cooking("alexsmobs:boiled_emu_egg_campfire", "minecraft:campfire_cooking", "item", "alexsmobs:emu_egg", "alexsmobs:boiled_emu_egg"),
                cooking("alexsmobs:boiled_emu_egg_smoking", "minecraft:smoking", "item", "alexsmobs:emu_egg", "alexsmobs:boiled_emu_egg"),
                cooking("naturalist:cooked_egg", "minecraft:smelting", "tag", "c:eggs", "naturalist:cooked_egg"),
                cooking("naturalist:cooked_egg_campfire", "minecraft:campfire_cooking", "tag", "c:eggs", "naturalist:cooked_egg"),
                cooking("naturalist:cooked_egg_smoking", "minecraft:smoking", "tag", "c:eggs", "naturalist:cooked_egg"),
                new RecipeInfo("test:wall", "test", "minecraft:crafting_shapeless", "test:wall", 1,
                        List.of(new IngredientRef("tag", "c:cobblestones", 1)), """
                        {"type":"minecraft:crafting_shapeless","ingredients":[{"tag":"c:cobblestones"}],
                         "result":{"item":"test:wall"}}
                        """));
        var live = snapshot("forge", items, Map.of(), recipes);

        var raw = by(BrokenTagDetector.detect(live), BrokenTagFinding::tag);
        assertEquals("#forge:eggs", raw.get("c:eggs").suggestedBridgeTag());
        assertEquals("#forge:cobblestone", raw.get("c:cobblestones").suggestedBridgeTag());

        var report = GapAnalyzer.analyze(live);
        assertTrue(report.untaggedLookalikes().isEmpty(), "Expected bridge-only plan without untagged suggestions");
        assertTrue(report.hardcodedRecipes().isEmpty(), "Expected bridge-only plan without hardcoded suggestions");
        assertEquals(2, report.brokenTags().size());
        assertEquals(2, report.summary().brokenTagCount());

        var broken = by(report.brokenTags(), BrokenTagFinding::tag);
        var eggs = broken.get("c:eggs");
        assertEquals("split_namespace:c:eggs", eggs.id());
        assertEquals("split_namespace", eggs.issueKind());
        assertEquals(3, eggs.recipeCount());
        assertNull(eggs.suggestedBridgeTag());
        assertEquals(0, eggs.bridgeMemberCount());
        assertTrue(eggs.reason().contains("#forge:eggs"), eggs.reason());
        assertTrue(eggs.reason().contains("disabled"), eggs.reason());
        assertTrue(eggs.reason().contains("collision"), eggs.reason());

        var cobble = broken.get("c:cobblestones");
        assertEquals("#forge:cobblestone", cobble.suggestedBridgeTag());
        assertEquals(1, cobble.bridgeMemberCount());

        var safePlan = new PatchPlan("1.20.1", "forge", "safe",
                report.brokenTags().stream().filter(f -> f.suggestedBridgeTag() != null)
                        .map(f -> new PatchPlan.TagAddition(f.tag(), List.of(f.suggestedBridgeTag()))).toList(),
                List.of(), List.of());
        assertEquals(List.of(), PlanCollisionChecker.check(live, safePlan, report.recipeCollisions()));

        // The final Apply guard must still catch the collision if the unsafe bridge is forced manually.
        var forcedUnsafe = new PatchPlan("1.20.1", "forge", "unsafe",
                List.of(new PatchPlan.TagAddition("c:eggs", List.of("#forge:eggs"))), List.of(), List.of());
        assertEquals(3, PlanCollisionChecker.check(live, forcedUnsafe, report.recipeCollisions()).size());
    }

    @Test
    void disablingUnsafeBridgeKeepsUnrelatedUntaggedHardcodedAndSafeBridgeSuggestions() {
        var items = List.of(
                item("alexsmobs:emu_egg", "Emu Egg", false, "forge:eggs"),
                food("alexsmobs:boiled_emu_egg", "Boiled Emu Egg", 4),
                item("minecraft:egg", "Egg", false, "forge:eggs"),
                food("naturalist:cooked_egg", "Cooked Egg", 4),
                item("minecraft:cobblestone", "Cobblestone", true, "forge:cobblestone"),
                item("test:wall", "Wall", true),
                food("farm:blueberries", "Blueberries", 2),
                food("fish:trout", "Trout", 2, "forge:raw_fishes"),
                food("minecraft:cod", "Cod", 2, "minecraft:fishes", "forge:raw_fishes"),
                food("kitchen:fish_soup", "Fish Soup", 6));
        var recipes = List.of(
                cooking("alexsmobs:boiled_emu_egg", "minecraft:smelting", "item", "alexsmobs:emu_egg", "alexsmobs:boiled_emu_egg"),
                cooking("naturalist:cooked_egg", "minecraft:smelting", "tag", "c:eggs", "naturalist:cooked_egg"),
                new RecipeInfo("test:wall", "test", "minecraft:crafting_shapeless", "test:wall", 1,
                        List.of(new IngredientRef("tag", "c:cobblestones", 1)), """
                        {"type":"minecraft:crafting_shapeless","ingredients":[{"tag":"c:cobblestones"}],
                         "result":{"item":"test:wall"}}
                        """),
                new RecipeInfo("kitchen:fish_soup", "kitchen", "minecraft:crafting_shapeless", "kitchen:fish_soup", 1,
                        List.of(new IngredientRef("item", "minecraft:cod", 1)), """
                        {"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:cod"}],
                         "result":{"item":"kitchen:fish_soup"}}
                        """));
        var live = snapshot("forge", items, Map.of(), recipes);

        var report = GapAnalyzer.analyze(live);
        var broken = by(report.brokenTags(), BrokenTagFinding::tag);
        assertNull(broken.get("c:eggs").suggestedBridgeTag());
        assertEquals("#forge:cobblestone", broken.get("c:cobblestones").suggestedBridgeTag());
        assertTrue(report.untaggedLookalikes().stream().anyMatch(f -> f.itemId().equals("farm:blueberries")));
        assertTrue(report.hardcodedRecipes().stream().anyMatch(f -> f.recipeId().equals("kitchen:fish_soup")));
    }

    private static RecipeInfo cooking(String id, String type, String kind, String input, String result) {
        return new RecipeInfo(id, id.split(":", 2)[0], type, result, 1,
                List.of(new IngredientRef(kind, input, 1)), """
                {"type":"%s","ingredient":{"%s":"%s"},"result":"%s"}
                """.formatted(type, kind, input, result));
    }

    private static RegistrySnapshot snapshot(String namespace, List<ItemInfo> items,
            Map<String, List<String>> tags, List<RecipeInfo> recipes) {
        boolean neo = namespace.equals("c");
        return new RegistrySnapshot(neo ? "1.21.1" : "1.20.1", neo ? "neoforge" : "forge", namespace,
                "2026-12-06T18:00:00Z", List.of(new ModInfo("decor", "Furniture Makers", "1.0")),
                items, tags, recipes);
    }

    private static ItemInfo item(String id, String name, boolean block, String... tags) {
        return new ItemInfo(id, id.split(":", 2)[0], name, false, 0, 0, block, List.of(tags));
    }

    private static ItemInfo food(String id, String name, int nutrition, String... tags) {
        return new ItemInfo(id, id.split(":", 2)[0], name, true, nutrition, 0.2, false, List.of(tags));
    }

    private static RecipeInfo recipe(String id, String... ingredients) {
        var references = java.util.Arrays.stream(ingredients)
                .map(item -> new IngredientRef("item", item, 1)).toList();
        return new RecipeInfo(id, id.split(":", 2)[0], "kitchen:cooking", "kitchen:meal", 2, references, "{}");
    }

    private static <T> Map<String, T> by(List<T> values, Function<T, String> key) {
        return values.stream().collect(Collectors.toMap(key, Function.identity()));
    }
}
