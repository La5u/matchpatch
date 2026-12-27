package dev.lasu.matchpatch.core.ui;

import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.DuplicateGroup;
import dev.lasu.matchpatch.core.analyze.HardcodedRecipeFinding;
import dev.lasu.matchpatch.core.analyze.RecipeCollisionFinding;
import dev.lasu.matchpatch.core.analyze.Summary;
import dev.lasu.matchpatch.core.analyze.UntaggedFinding;
import dev.lasu.matchpatch.core.analyze.WoodMatrix;
import dev.lasu.matchpatch.core.config.AlmostUnifiedState;
import dev.lasu.matchpatch.core.config.EveryCompatState;
import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.FluidCatalog;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.RecipeGridInfo;
import dev.lasu.matchpatch.core.server.ApplyState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class MatchPatchControllerTest {
    private static final String RECIPE = "test:chair";
    private static final String OAK = "minecraft:oak_planks";
    private static final String MODDED = "test:fir_planks";
    private static final String TAG = "minecraft:planks";
    private static final int SLOT_X = 284;
    private static final int SLOT_Y = 77;

    private final FakeUiHost host = new FakeUiHost();
    private MatchPatchController controller;
    private OpenUiPayload payload;

    @BeforeEach
    void init() {
        var finding = new HardcodedRecipeFinding("fix", RECIPE, "test", "minecraft:crafting_shaped",
                RECIPE, 2, OAK, TAG, "wood", 1, "Uses a specific plank.", true, null);
        var untagged = new UntaggedFinding("tag", MODDED, "test", "Fir Planks", "wood", TAG, 1,
                "This plank is missing its tag.", List.of(), false, 0);
        var duplicate = new DuplicateGroup("chairs", "chair", "forge:chairs",
                List.of(new DuplicateGroup.Item(RECIPE, "test", "Chair")), List.of());
        var collision = new RecipeCollisionFinding("conflict", RECIPE, "test:stool", "test", "test",
                finding.recipeType(), RECIPE, "test:stool", OAK, "Same inputs.");
        var wood = new WoodMatrix(List.of(new WoodMatrix.WoodSet("test:fir", "test", "Fir", MODDED)),
                List.of(new WoodMatrix.DecorMod("mcwfurnitures", "Macaw's Furniture")), Map.of());
        var report = new AuditReport("1.20.1", "forge", "forge", new Summary(1, 3, 2, 1, 1, 1, 1, 70, 1, 0),
                List.of(untagged), List.of(finding), List.of(duplicate), wood, List.of(collision), List.of(),
                List.of("Example scan warning"));
        List<List<String>> slots = new ArrayList<>(Collections.nCopies(9, List.of()));
        slots.set(0, List.of(OAK));
        slots.set(1, List.of(OAK));
        slots.set(3, List.of("#" + TAG));
        var grid = new RecipeGridInfo(RECIPE, finding.recipeType(), RECIPE, 2, slots, true);
        var apply = new ApplyState(null, true, "world", "datapack", true, List.of());
        var compat = new EveryCompatState(true, true, null, Map.of("mcfur", Map.of("chair", true)));
        var au = new AlmostUnifiedState(true, true, null, null, null);
        payload = new OpenUiPayload(report, apply, null, compat, au,
                true, "World", "datapack", List.of(grid), true);
        controller = new MatchPatchController(host, payload);
        controller.init(432, 270);
    }

    @Test void diagnoseShowsLiveInputsAndOpensEditorWithoutStaging() {
        host.press("tab.diagnose");
        host.textBoxes.get("search").accept(RECIPE);
        controller.render(55, 55);
        host.assertButtonLabelsFit();
        assertTrue(host.text.contains("Makes 2 x test:chair"));
        assertTrue(host.text.contains("Overlaps test:stool"));
        host.press("diagnose.action");
        assertEquals(RECIPE, controller.selectedRecipeId());
        assertEquals(0, controller.stagedCount());
        assertNull(host.request);
    }

    @Test void diagnosedTagBridgeIsAnExplicitReversibleDraftChange() {
        var broken = new dev.lasu.matchpatch.core.analyze.BrokenTagFinding("split_namespace:test:wood",
                "test:wood", "split_namespace", 1, List.of(RECIPE), "#" + TAG, 1, "Missing bridge");
        var old = payload.report();
        var report = new AuditReport(old.mcVersion(), old.loader(), old.tagNamespace(), old.summary(),
                old.untaggedLookalikes(), old.hardcodedRecipes(), old.duplicateGroups(), old.woodMatrix(),
                old.recipeCollisions(), List.of(broken), old.warnings());
        var evidence = new dev.lasu.matchpatch.core.net.UiSyncPayload.Diagnostics(
                Map.of(RECIPE, List.of("base", "override")), Map.of("test:wood", List.of("#test:child")),
                Map.of("test:wood", List.of("a:missing")), List.of(), List.of("Past crash · clue"), Map.of());
        var next = new OpenUiPayload(report, payload.applyState(), null, payload.everyCompat(), payload.almostUnified(),
                true, "World", "datapack", payload.recipeGrids(), false, evidence);
        controller = new MatchPatchController(host, next);
        controller.init(432, 270);
        host.press("tab.diagnose");
        host.textBoxes.get("search").accept("#test:wood");
        controller.render(0, 0);
        assertTrue(host.text.contains("Declared #test:child"));
        host.press("diagnose.action");
        assertEquals(1, controller.stagedCount());
        assertNull(host.request);
        host.press("diagnose.action");
        assertEquals(0, controller.stagedCount());
        var index = new DiagnosticIndex(next, host);
        var detail = index.details(index.search(RECIPE, DiagnosticIndex.Kind.PACK).get(0));
        assertFalse(detail.contains(RECIPE), "the row already shows the ID");
        assertTrue(detail.indexOf("1. base") >= 0);
        assertTrue(detail.indexOf("2. override") > detail.indexOf("1. base"));
        assertEquals(1, index.search("clue", DiagnosticIndex.Kind.LOG).size());
    }

    @Test void selectShownSkipsDisabledBridgeWhilePreservingDiagnosticAndSafeBridge() {
        var unsafe = new dev.lasu.matchpatch.core.analyze.BrokenTagFinding("split_namespace:c:eggs",
                "c:eggs", "split_namespace", 3, List.of("naturalist:cooked_egg"), null, 0,
                "The recipe tag uses a different namespace. Bridging #forge:eggs is disabled because it would cause 3 recipe collisions (alexsmobs:boiled_emu_egg vs naturalist:cooked_egg).");
        var safe = new dev.lasu.matchpatch.core.analyze.BrokenTagFinding("split_namespace:c:cobblestones",
                "c:cobblestones", "split_namespace", 1, List.of("test:wall"), "#forge:cobblestone", 1,
                "The recipe tag uses a different namespace. Bridging it adds members from #forge:cobblestone.");
        var old = payload.report();
        var report = new AuditReport(old.mcVersion(), old.loader(), old.tagNamespace(), old.summary(),
                List.of(), List.of(), List.of(), old.woodMatrix(), List.of(), List.of(unsafe, safe), List.of());
        var next = new OpenUiPayload(report, payload.applyState(), null, payload.everyCompat(), payload.almostUnified(),
                true, "World", "datapack", payload.recipeGrids(), false);
        controller = new MatchPatchController(host, next);
        controller.init(432, 270);
        host.press("selectShown");
        assertEquals(1, controller.stagedCount());
        host.press("tab.diagnose");
        host.textBoxes.get("search").accept("#c:eggs");
        controller.render(0, 0);
        assertTrue(host.text.stream().anyMatch(line -> line.contains("disabled")));
        assertFalse(host.buttons.get("diagnose.action").active);
        host.press("tab.draft");
        host.press("action.apply");
        var plan = host.request.plan();
        assertEquals(1, plan.tagAdditions().size());
        assertEquals("c:cobblestones", plan.tagAdditions().get(0).tag());
        assertEquals(List.of("#forge:cobblestone"), plan.tagAdditions().get(0).items());
    }

    @Test
    void tooltipsOnlySayWhatTheScreenDoesNot() {
        controller.render(55, 55);
        assertEquals(List.of("This plank is missing its tag.", "Used by 1 recipe"), host.tooltip);
        host.press("tab.recipes");
        host.tooltip = List.of();
        controller.render(200, 55);
        assertTrue(host.tooltip.size() <= 1, host.tooltip.toString());
        assertFalse(host.text.stream().anyMatch(line -> line.contains("100%")));
        host.press("tab.draft");
        host.tooltip = List.of();
        controller.render(380, 15);
        assertEquals(List.of(), host.tooltip);
        controller.render(300, 53);
        assertTrue(String.join(" ", host.tooltip).contains("/mp target"));
    }

    @Test
    void shortcutsSearchSaveAndCopy() {
        assertTrue(controller.keyPressed('F', 2, "f"));
        assertEquals("search", host.focused);
        host.textBoxes.get("search").accept("nothing matches this");
        controller.render(200, 55);
        assertFalse(controller.keyPressed('C', 2, "c"));
        assertTrue(controller.mouseClicked(30, 35, 1));
        controller.render(200, 55);
        assertTrue(controller.keyPressed('C', 2, "c"));
        assertEquals(MODDED, host.clipboard);
        host.press("tab.recipes");
        controller.render(200, 55);
        controller.keyPressed('C', 2, "c");
        assertEquals(RECIPE, host.clipboard);
        host.press("tab.draft");
        assertFalse(controller.keyPressed('F', 2, "f"));
        controller.keyPressed('S', 2, "s");
        assertEquals(ActionType.SAVE_DRAFT, host.request.type());
        host.request = null;
        controller.keyPressed('S', 2, "s");
        assertNull(host.request, "one save at a time");
    }

    @Test
    void reviewIsReadOnlyAndCountsRecipesOnceAcrossTagSlotAndOutputChanges() {
        host.press("selectShown");
        host.press("tab.draft");
        host.press("draft.review");
        controller.render(70, 32);
        assertTrue(host.text.contains("1 recipe"));
        assertTrue(host.text.contains("via tags"));
        assertTrue(host.text.contains("Added by patch"));
        assertTrue(String.join(" ", host.tooltip).contains("Hidden inputs"));
        controller.mouseClicked(22, 56, 0);
        assertEquals(1, controller.stagedCount());
        assertNull(host.request);
        host.press("tab.recipes");
        host.press("selectShown");
        host.press("output.plus");
        host.press("tab.draft");
        host.text.clear();
        controller.render(0, 0);
        assertTrue(host.text.contains("1 recipe"));
        assertTrue(host.text.stream().noneMatch(line -> line.contains("via tags")), "no zero count");
        assertTrue(host.text.contains("x2 -> "));
        assertTrue(host.text.contains("x3"));
        assertTrue(host.text.stream().anyMatch(line -> line.startsWith("minecraft:oak")));
        assertTrue(host.text.stream().anyMatch(line -> line.endsWith(" -> #planks")), host.text.toString());
        host.press("draft.review");
        controller.mouseClicked(22, 56, 0);
        assertEquals(2, controller.stagedCount());
        host.press("action.apply");
        assertTrue(host.request.plan().tagAdditions().isEmpty());
    }

    @Test
    void reviewComparesToActivePlanAndShowsRestoresAndSlotOverrides() {
        var active = new PatchPlan("1.20.1", "forge", "test",
                List.of(new PatchPlan.TagAddition(TAG, List.of(MODDED))),
                List.of(new PatchPlan.RecipeRewrite(RECIPE, OAK, TAG, 4)),
                List.of(new PatchPlan.CustomConversion("test:convert", OAK, MODDED, 2)), List.of("test:disabled"));
        var apply = new ApplyState(active, true, "world", "datapack", true, List.of());
        var grid = payload.recipeGrids().get(0);
        var grids = Map.of(RECIPE, grid);
        var staged = new StagedChanges();
        staged.load(new OpenUiPayload(payload.report(), apply, null, payload.everyCompat(), payload.almostUnified(),
                true, "World", "datapack", List.of(grid)));
        assertTrue(staged.review(grids).changes().isEmpty());
        staged.setSlot(RECIPE, 0, OAK, "item:" + MODDED);
        var edited = staged.review(grids);
        assertEquals(1, edited.directRecipes());
        assertEquals(List.of(new StagedChanges.Change(RECIPE + " / Slot 1", "#" + TAG, MODDED)), edited.changes());
        var empty = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(), List.of());
        var draft = new DraftState(empty, null, null, "kubejs", 0);
        staged.load(new OpenUiPayload(payload.report(), apply, draft, payload.everyCompat(), payload.almostUnified(),
                true, "World", "kubejs", List.of(grid)));
        staged.setWood("test", "fir", false);
        var restored = staged.review(grids);
        assertEquals(3, restored.directRecipes());
        assertEquals(0, restored.tagRecipes());
        assertTrue(restored.changes().contains(new StagedChanges.Change(RECIPE + " / Output", "x4", "x2")));
        assertTrue(restored.changes().contains(new StagedChanges.Change("test:disabled", "Disabled", "Enabled")));
        assertTrue(restored.changes().contains(new StagedChanges.Change("Format", "datapack", "kubejs")));
        assertTrue(restored.changes().contains(new StagedChanges.Change("Wood test:fir", "Enabled", "Disabled")));
        assertTrue(restored.changes().contains(new StagedChanges.Change("#" + TAG + " / " + MODDED, "Added by patch", "No patch")));
        assertTrue(restored.changes().contains(new StagedChanges.Change("test:convert / Conversion",
                OAK + " -> " + MODDED + " x2", "No conversion")));
    }

    private static RecipeCollisionFinding clash(String modA, String modB) {
        return new RecipeCollisionFinding("collision:" + modA + "|" + modB, modA + ":egg", modB + ":egg", modA, modB,
                "minecraft:smelting", modA + ":fried", modB + ":fried", "minecraft:egg", "Same furnace.");
    }

    private void openConflicts(RecipeCollisionFinding... collisions) {
        var old = payload.report();
        var report = new AuditReport(old.mcVersion(), old.loader(), old.tagNamespace(), old.summary(), List.of(), List.of(),
                List.of(), old.woodMatrix(), List.of(collisions), List.of(), List.of());
        controller = new MatchPatchController(host, new OpenUiPayload(report, payload.applyState(), null,
                payload.everyCompat(), payload.almostUnified(), true, "World", "datapack", payload.recipeGrids(), false));
        controller.init(640, 400);
        host.press("tab.conflicts");
        host.text.clear();
        controller.render(0, 0);
    }

    @Test
    void machineConflictsKeepFluidQuantitiesAndNeverRenderCompoundResultsAsItemIds() {
        host.names.put("pack:leaf", "Leaf");
        openConflicts(new RecipeCollisionFinding("collision:a|b", "a:brew", "b:brew", "a", "b",
                "create:mixing", "500 mB pack:tea", "250 mB pack:milk + minecraft:glass_bottle",
                "250 mB minecraft:water + pack:leaf", "Check the heat and filters."));
        assertTrue(host.text.contains("250 mB Water + Leaf"), host.text.toString());
        assertTrue(host.text.contains("500 mB Tea"));
        assertTrue(host.icons.values().stream().noneMatch(value -> value.contains(" ")));
        host.textBoxes.get("search").accept("pack:milk");
        host.text.clear();
        controller.render(0, 0);
        assertTrue(host.text.contains("Mixing, 2 different results"));
    }

    @Test
    void recipesThatAllClashShareOneHeadingAndOneOfThemStays() {
        openConflicts(clash("a", "b"), clash("a", "c"), clash("b", "c"));
        assertTrue(host.text.contains("Smelting, 3 different results"));
        for (String mod : List.of("b", "c")) {
            assertEquals(1, host.text.stream().filter((mod + ":egg")::equals).count());
        }
        int top = 56;
        controller.mouseClicked(16, top + 22, 0);
        controller.mouseClicked(16, top + 44, 0);
        host.press("action.apply");
        assertEquals(List.of("a:egg", "b:egg"), host.request.plan().recipeRemovals());
        controller.onActionResponse(new ActionResponse(false, "", false, null));
        controller.mouseClicked(16, top + 66, 0);
        host.press("action.apply");
        assertEquals(java.util.Set.of("b:egg", "c:egg"), java.util.Set.copyOf(host.request.plan().recipeRemovals()));
    }

    @Test
    void recipesThatDoNotAllClashKeepSeparateHeadings() {
        openConflicts(clash("a", "b"), clash("b", "c"));
        assertEquals(2, host.text.stream().filter("Smelting, 2 different results"::equals).count());
        host.textBoxes.get("search").accept("c:egg");
        assertFalse(host.buttons.get("conflict.dropmod").active, "acts on a row that the search hides");
        host.textBoxes.get("search").accept("");
        assertTrue(host.buttons.get("conflict.dropmod").active);
        controller.mouseClicked(60, 78, 0);
        host.press("conflict.dropmod");
        host.press("action.apply");
        assertEquals(List.of("a:egg"), host.request.plan().recipeRemovals());
    }

    @Test
    void recipesWithTheSameResultShareTheHeadingOfTheRecipeTheyBothClashWith() {
        var grid = "minecraft:string, — / minecraft:string, minecraft:stick";
        java.util.function.BiFunction<String, String, RecipeCollisionFinding> pair = (a, b) -> new RecipeCollisionFinding(
                a + "|" + b, a, b, "test", "test", "minecraft:crafting_shaped", a.equals("test:x") ? "test:x" : "test:y",
                b.equals("test:x") ? "test:x" : "test:y", grid, "Same grid.");
        openConflicts(pair.apply("test:y1", "test:x"), pair.apply("test:x", "test:y2"));
        assertEquals(1, host.text.stream().filter("Crafting Shaped, 2 different results"::equals).count());
        assertTrue(host.text.containsAll(List.of("test:y1", "test:y2")));
        assertTrue(host.text.stream().anyMatch(line -> line.startsWith("2x ") && line.contains(" + ")), host.text.toString());
    }

    @Test
    void recipesThatClashOnDifferentInputsKeepSeparateHeadings() {
        java.util.function.BiFunction<RecipeCollisionFinding, String, RecipeCollisionFinding> on = (f, input) ->
                new RecipeCollisionFinding(f.id(), f.recipeA(), f.recipeB(), f.modA(), f.modB(), f.recipeType(),
                        f.resultA(), f.resultB(), input, f.reason());
        openConflicts(on.apply(clash("a", "b"), "minecraft:copper_ingot"), on.apply(clash("a", "c"), "minecraft:iron_ingot"),
                on.apply(clash("b", "c"), "minecraft:gold_ingot"));
        assertEquals(3, host.text.stream().filter("Smelting, 2 different results"::equals).count());
        // b loses to a on one input, so dropping a has to bring b back even though c is still enabled.
        controller.mouseClicked(16, 56 + 44, 0);
        controller.mouseClicked(16, 56 + 22, 0);
        host.press("action.apply");
        assertEquals(List.of("a:egg"), host.request.plan().recipeRemovals());
    }

    @Test
    void theDropButtonFollowsTheCheckboxOfTheSelectedRecipe() {
        openConflicts(clash("a", "b"));
        controller.mouseClicked(16, 56 + 22, 0);
        assertTrue(host.buttons.get("conflict.dropmod").label.startsWith("Re-enable"));
        host.press("conflict.dropmod");
        assertEquals(0, controller.stagedCount());
    }

    @Test
    void everyPlaceOnEveryTabCanBeHovered() {
        openConflicts(clash("a", "b"), clash("b", "c"));
        for (String tab : List.of("items", "recipes", "conflicts", "wood", "diagnose", "draft")) {
            if (!tab.equals("conflicts")) host.press("tab." + tab);
            for (int y = 0; y < 400; y += 5) {
                for (int x = 0; x < 640; x += 5) controller.render(x, y);
            }
            if (tab.equals("conflicts")) host.press("tab.items");
        }
    }

    private OpenUiPayload answer(PatchPlan active, DraftState draft) {
        return new OpenUiPayload(payload.report(), new ApplyState(active, true, "world", "datapack", true, List.of()), draft,
                payload.everyCompat(), payload.almostUnified(), true, "World", "datapack", payload.recipeGrids(), false);
    }

    private String status() {
        host.text.clear();
        controller.render(0, 0);
        return host.text.toString();
    }

    private void undoEdit() {
        assertTrue(controller.keyPressed('Z', 2, "z"));
    }

    private void redoEdit() {
        assertTrue(controller.keyPressed('Y', 2, "y"));
    }

    @Test
    void ctrlZAndCtrlYWalkThroughEveryEdit() {
        host.press("tab.recipes");
        int start = controller.stagedCount();
        for (int i = 0; i < 40; i++) host.press("output.plus");
        host.press("tab.wood");
        controller.mouseClicked(16, 60, 0);
        int all = controller.stagedCount();
        assertTrue(all > start);
        assertTrue(status().contains("not saved"));
        for (int i = 0; i < 41; i++) undoEdit();
        assertEquals(start, controller.stagedCount());
        assertFalse(status().contains("not saved"));
        undoEdit();
        assertEquals("No more edits to undo.", controller.statusMessage());
        for (int i = 0; i < 41; i++) redoEdit();
        assertEquals(all, controller.stagedCount());
        redoEdit();
        assertEquals("No edits to redo.", controller.statusMessage());
        host.press("tab.draft");
        host.press("action.apply");
        assertEquals(42, host.request.plan().recipeRewrites().get(0).outputCountOverride());
        // Nothing moves while the server works.
        undoEdit();
        assertEquals(all, controller.stagedCount());
    }

    @Test
    void aNewEditForgetsRedoAndKeyNamesFollowTheKeyboardLayout() {
        host.press("tab.recipes");
        host.press("output.plus");
        // A German keyboard reports its Z key with the code of Y.
        controller.keyPressed('Y', 2, "z");
        assertEquals(0, controller.stagedCount());
        controller.keyPressed('Z', 2 | 1, null);
        assertEquals(1, controller.stagedCount());
        undoEdit();
        assertFalse(controller.keyPressed('Z', 2 | 4, "z"));
        assertFalse(controller.keyPressed('Z', 0, "z"));
        host.press("recipe.disable");
        redoEdit();
        assertEquals("No edits to redo.", controller.statusMessage());
        assertEquals(1, controller.stagedCount());
    }

    @Test
    void undoingEditsWorksAcrossApplyAndClearDraft() {
        host.press("tab.recipes");
        host.press("output.plus");
        host.press("output.plus");
        host.press("tab.draft");
        host.press("action.apply");
        var active = host.request.plan();
        controller.onActionResponse(new ActionResponse(true, "", false, answer(active, null)));
        assertFalse(status().contains("not saved"));
        undoEdit();
        assertTrue(status().contains("not saved"));
        host.press("action.save_draft");
        assertEquals(3, host.request.plan().recipeRewrites().get(0).outputCountOverride());
        controller.onActionResponse(new ActionResponse(true, "", false, null));
        assertFalse(status().contains("not saved"));
        redoEdit();
        assertTrue(status().contains("not saved"));
        undoEdit();
        assertFalse(status().contains("not saved"));

        host.press("action.clear_draft");
        controller.onActionResponse(new ActionResponse(true, "", false, answer(active, null)));
        undoEdit();
        host.press("action.save_draft");
        assertEquals(3, host.request.plan().recipeRewrites().get(0).outputCountOverride());
    }

    @Test
    void undoSkipsStepsThatSavedCompanionSettingsMadeEmpty() {
        host.press("tab.recipes");
        host.press("output.plus");
        host.press("tab.wood");
        controller.mouseClicked(16, 60, 0);
        assertEquals(2, controller.stagedCount());
        host.press("action.save_companion_config");
        controller.onActionResponse(new ActionResponse(true, "", false, answer(null, null)));
        assertEquals(1, controller.stagedCount());
        undoEdit();
        assertEquals(0, controller.stagedCount());
        assertFalse(status().contains("not saved"));
    }

    @Test
    void savingCompanionSettingsAfterTheirWriteFailedDuringApplyLeavesNothingUnsaved() {
        host.press("selectShown");
        host.press("tab.wood");
        controller.mouseClicked(16, 60, 0);
        host.press("tab.draft");
        host.press("action.apply");
        var sent = host.request;
        var active = answer(sent.plan(), new DraftState(null, sent.everyCompatEdits(), sent.almostUnifiedEdits(), "datapack", 1));
        controller.onActionResponse(new ActionResponse(false, "", false, active));
        host.text.clear();
        controller.render(0, 0);
        assertTrue(host.text.stream().anyMatch(line -> line.contains("not saved")), host.text.toString());
        host.press("tab.wood");
        host.press("action.save_companion_config");
        controller.onActionResponse(new ActionResponse(true, "", false, answer(sent.plan(), null)));
        host.text.clear();
        controller.render(0, 0);
        assertFalse(host.text.stream().anyMatch(line -> line.contains("not saved")), host.text.toString());
    }

    @Test
    void anEmptySavedDraftCanBeCleared() {
        host.press("tab.draft");
        assertFalse(host.buttons.get("action.clear_draft").active);
        host.press("action.save_draft");
        controller.onActionResponse(new ActionResponse(true, "", false, null));
        assertTrue(host.buttons.get("action.clear_draft").active);
    }

    @Test
    void savingOnlyCompanionSettingsLeavesTagEditsUnsaved() {
        host.press("selectShown");
        host.press("tab.wood");
        controller.render(0, 0);
        controller.mouseClicked(16, 60, 0);
        host.press("action.save_companion_config");
        controller.onActionResponse(new ActionResponse(true, "", false, payload));
        host.text.clear();
        controller.render(0, 0);
        assertTrue(host.text.stream().anyMatch(line -> line.contains("not saved")), host.text.toString());

        controller = new MatchPatchController(host, payload);
        controller.init(640, 400);
        host.press("tab.wood");
        controller.mouseClicked(16, 60, 0);
        host.press("action.save_companion_config");
        controller.onActionResponse(new ActionResponse(true, "", false, payload));
        host.text.clear();
        controller.render(0, 0);
        assertFalse(host.text.stream().anyMatch(line -> line.contains("not saved")), host.text.toString());
    }

    @Test
    void reviewPutsEntriesOfOneTagInOneRow() {
        var staged = new StagedChanges();
        staged.load(payload);
        staged.setTag(TAG, List.of(MODDED, "#test:more", "test:elm"), true);
        assertEquals(List.of(new StagedChanges.Change("#" + TAG, "No patch", "3 added",
                List.of("+ " + MODDED, "+ #test:more", "+ test:elm"))), staged.review(Map.of()).changes());
    }

    @Test
    void failedCompanionUndoKeepsStagedSettingsAndPartialResetIsNotUnsaved() {
        var staged = new StagedChanges();
        staged.load(payload);
        staged.setWood("test", "fir", false);
        staged.companionsAnswered(payload, false);
        assertEquals(1, staged.everyCompatCount());
        staged.companionsAnswered(payload, true);
        assertEquals(0, staged.everyCompatCount());
        host.press("selectShown");
        host.press("tab.draft");
        host.press("action.reset");
        host.press("action.reset");
        assertEquals(ActionType.RESET, host.request.type());
        controller.onActionResponse(new ActionResponse(false, "", false, payload));
        host.text.clear();
        controller.render(0, 0);
        assertFalse(host.text.stream().anyMatch(line -> line.contains("not saved")));
    }

    @Test
    void resetAsksOnItsButtonAndAnyEditCancelsIt() {
        host.press("tab.recipes");
        host.press("selectShown");
        host.press("action.apply");
        controller.onActionResponse(new ActionResponse(true, "", false, answer(host.request.plan(), null)));
        host.press("tab.draft");
        host.press("action.reset");
        assertEquals("Confirm?", host.buttons.get("action.reset").label);
        host.press("format");
        controller.keyPressed('Z', 2, "z");
        assertEquals("Reset All", host.buttons.get("action.reset").label);
        host.press("action.reset");
        assertNotEquals(ActionType.RESET, host.request.type());
        host.press("tab.items");
        host.press("tab.draft");
        assertEquals("Reset All", host.buttons.get("action.reset").label);
        host.press("action.reset");
        host.press("action.reset");
        assertEquals(ActionType.RESET, host.request.type());
    }

    @Test
    void onlyTheCrossRemovesAStagedRow() {
        host.press("tab.recipes");
        host.press("selectShown");
        int staged = controller.stagedCount();
        assertTrue(staged > 0);
        host.press("tab.draft");
        int y = 35 + 21 + 5;
        controller.mouseClicked(60, y, 0);
        assertEquals(staged, controller.stagedCount());
        controller.mouseClicked(16, y, 0);
        assertEquals(staged - 1, controller.stagedCount());
    }

    private static HardcodedRecipeFinding finding(String recipe, String item, double score, boolean fixable) {
        return finding(recipe, item, score, fixable, recipe);
    }

    private static HardcodedRecipeFinding finding(String recipe, String item, double score, boolean fixable, String result) {
        return new HardcodedRecipeFinding("fix:" + recipe, recipe, "test", "minecraft:crafting_shaped", result, 1,
                item, TAG, "wood", score, "Reason.", fixable, null);
    }

    private void open(List<HardcodedRecipeFinding> findings) {
        var old = payload.report();
        var report = new AuditReport(old.mcVersion(), old.loader(), old.tagNamespace(), old.summary(), List.of(),
                findings, List.of(), old.woodMatrix(), List.of(), List.of(), List.of());
        controller = new MatchPatchController(host, new OpenUiPayload(report, payload.applyState(), null,
                payload.everyCompat(), payload.almostUnified(), true, "World", "datapack", payload.recipeGrids()));
        controller.init(432, 270);
        host.press("tab.recipes");
        host.text.clear();
        controller.render(0, 0);
    }

    @Test
    void recipesWithTheSameReplacementShareOneHeading() {
        open(List.of(finding("test:a", OAK, 1, true), finding("test:lone", MODDED, 1, true),
                finding("test:b", OAK, 1, true), finding("test:locked", OAK, 1, false)));
        assertEquals(1, host.text.stream().filter(line -> line.startsWith(OAK + " ->")).count());
        assertEquals(1, host.text.stream().filter(line -> line.startsWith("Fir Planks ->")).count());
        assertTrue(host.text.contains("3 recipes"));
        assertTrue(host.text.containsAll(List.of("test:a", "test:b", "test:locked")));
        assertEquals("test:a", controller.selectedRecipeId());
        int x = 12, header = 55, row = 22;
        controller.mouseClicked(x + 30, header, 0);
        assertEquals(0, controller.stagedCount());
        assertEquals("test:a", controller.selectedRecipeId());
        controller.mouseClicked(x, header + row, 0);
        assertEquals(0, controller.stagedCount(), "the guide left of a checkbox must not toggle the row");
        controller.mouseClicked(x + 12, header + row, 0);
        host.text.clear();
        controller.render(0, 0);
        assertTrue(host.text.contains("3 recipes, 1 selected"));
        controller.mouseClicked(x, header, 0);
        assertEquals(2, controller.stagedCount());
        controller.mouseClicked(x, header, 0);
        assertEquals(0, controller.stagedCount());
        host.textBoxes.get("search").accept("test:b");
        assertEquals("test:b", controller.selectedRecipeId());
    }

    private boolean isStaged(String recipe) {
        host.press("action.apply");
        var rewrites = host.request.plan().recipeRewrites();
        controller.onActionResponse(new ActionResponse(false, "", false, null));
        return rewrites.stream().anyMatch(rewrite -> rewrite.recipeId().equals(recipe));
    }

    @Test
    void shiftClickCopiesTheFirstRowsStateToTheRangeInOneUndoStep() {
        open(List.of(finding("test:a", OAK, 1, true), finding("test:locked", OAK, 1, false),
                finding("test:b", OAK, 1, true), finding("test:c", OAK, 1, true)));
        int x = 24, first = 55 + 22;
        host.shift = true;
        controller.mouseClicked(x, first, 0);
        assertEquals(1, controller.stagedCount());
        controller.mouseClicked(x, first + 2 * 22, 0);
        assertEquals(2, controller.stagedCount());
        controller.mouseClicked(x, first + 3 * 22, 0);
        assertEquals(3, controller.stagedCount());
        assertFalse(isStaged("test:locked"));
        undoEdit();
        assertEquals(2, controller.stagedCount());
        host.shift = false;
        controller.mouseClicked(x, first + 2 * 22, 0);
        assertEquals(1, controller.stagedCount());
        host.shift = true;
        controller.mouseClicked(x, first, 0);
        assertEquals(0, controller.stagedCount());
    }

    @Test
    void headingNamesTheChangeAndIndentsTheRecipesWithTheirCheckboxes() {
        host.names.put(OAK, "Oak Planks");
        open(java.util.stream.IntStream.range(0, 16).mapToObj(i -> finding("test:chair_" + i, OAK, 1, true)).toList());
        controller.init(680, 380);
        host.textBoxes.get("search").accept("oak planks");
        host.text.clear();
        host.icons.clear();
        controller.render(100, 54);
        assertTrue(host.text.contains("Oak Planks -> any planks (16 recipes)"), host.text.toString());
        assertTrue(host.tooltip.contains("minecraft:oak_planks -> #minecraft:planks"));
        assertEquals(OAK, host.icons.get("27,52"));
        assertEquals("test:chair_0", host.icons.get("39,74"));
        controller.mouseClicked(14, 55, 0);
        assertEquals(16, controller.stagedCount());
        undoEdit();
        assertEquals(0, controller.stagedCount());
        controller.init(350, 240);
        host.text.clear();
        controller.render(15, 55);
        assertTrue(host.text.contains("16 recipes"), host.text.toString());
        assertTrue(String.join(" ", host.tooltip).contains("any planks (16 recipes)"));
    }

    @Test
    void arrowsMoveTheSelectionPastHeadingsAndEnterTogglesIt() {
        open(List.of(finding("test:a", OAK, 1, true), finding("test:b", OAK, 1, true), finding("test:lone", MODDED, 1, true)));
        assertEquals("test:a", controller.selectedRecipeId());
        assertTrue(controller.arrowPressed(265));
        assertEquals("test:a", controller.selectedRecipeId());
        host.focused = "search";
        controller.arrowPressed(264);
        assertNull(host.focused);
        assertEquals("test:b", controller.selectedRecipeId());
        controller.arrowPressed(264);
        assertEquals("test:lone", controller.selectedRecipeId());
        controller.arrowPressed(267);
        assertEquals(RECIPE, controller.selectedRecipeId());
        controller.arrowPressed(265);
        assertTrue(controller.keyPressed(257, 0, null));
        assertTrue(isStaged("test:lone"));
        controller.arrowPressed(266);
        assertEquals("test:a", controller.selectedRecipeId());
        assertFalse(controller.arrowPressed(257));
        for (String tab : List.of("items", "conflicts", "wood", "diagnose")) {
            host.press("tab." + tab);
            assertTrue(controller.arrowPressed(264), tab);
            controller.arrowPressed(265);
            controller.render(0, 0);
        }
        host.press("tab.draft");
        assertFalse(controller.arrowPressed(264));
        assertFalse(controller.keyPressed(257, 0, null));
    }

    @Test
    void enterShowsTheRowThatItToggles() {
        var many = new ArrayList<HardcodedRecipeFinding>();
        for (int i = 10; i < 60; i++) many.add(finding("test:r" + i, OAK, 1, true));
        open(many);
        for (int i = 0; i < 10; i++) controller.arrowPressed(267);
        for (int i = 0; i < 2; i++) controller.arrowPressed(265);
        String selected = controller.selectedRecipeId();
        for (Runnable away : List.<Runnable>of(() -> host.press("sort"), () -> controller.mouseScrolled(30, 100, 100))) {
            away.run();
            controller.keyPressed(257, 0, null);
            host.text.clear();
            host.fills.clear();
            controller.render(0, 0);
            assertEquals(selected, controller.selectedRecipeId());
            assertTrue(host.fills.stream().anyMatch(fill -> fill.startsWith("10,") && fill.endsWith("," + 0xFFFFAA00)), "selected row is hidden: " + host.fills);
        }
    }

    @Test
    void keysAndSortingWorkOnEmptyLists() {
        for (String tab : List.of("items", "recipes", "conflicts", "wood", "diagnose")) {
            host.press("tab." + tab);
            host.textBoxes.get("search").accept("nothing matches this");
            for (int key : List.of(264, 265, 266, 267)) controller.arrowPressed(key);
            if (host.buttons.containsKey("sort")) host.press("sort");
            controller.keyPressed(257, 0, null);
            controller.render(20, 60);
        }
        assertEquals(0, controller.stagedCount());
    }

    @Test
    void rowsSayTheModAndTheReplacementOnce() {
        open(List.of(finding("macaw:red_chair", OAK, 1, true), finding("macaw:blue_chair", OAK, 1, true),
                finding("macaw:green_chair", OAK, 1, true)));
        assertEquals(1, host.text.stream().filter("Macaw"::equals).count(), host.text.toString());
        host.press("selectShown");
        host.press("tab.draft");
        host.press("draft.review");
        host.text.clear();
        controller.render(70, 60);
        assertEquals(1, host.text.stream().filter(line -> line.contains(" -> ")).count(), host.text.toString());
        assertTrue(host.text.stream().anyMatch(line -> line.startsWith("3 recipes: Red Chair, Blue Chair")), host.text.toString());
        assertTrue(String.join(" ", host.tooltip).contains("macaw: red_chair, blue_chair, green_chair"), host.tooltip.toString());
    }

    @Test
    void recipesWithTheSameNameStillGetTheirPath() {
        open(List.of(finding("a:stew_from_red", OAK, 1, true, "a:stew"), finding("a:stew_from_brown", OAK, 1, true, "a:stew")));
        assertTrue(host.text.containsAll(List.of("stew_from_red", "stew_from_brown")), host.text.toString());
    }

    @Test
    void enterTogglesInEveryListTab() {
        for (String tab : List.of("items", "recipes", "conflicts", "wood")) {
            host.press("tab." + tab);
            controller.arrowPressed(264);
            int before = controller.stagedCount();
            host.typing = true;
            assertFalse(controller.keyPressed(257, 0, null));
            host.typing = false;
            controller.keyPressed(257, 0, null);
            assertEquals(before + 1, controller.stagedCount(), tab);
        }
    }

    @Test
    void sortsByNameOrModAndKeepsAnExactMatchFirst() {
        open(List.of(finding("zmod:apple", OAK, 1, true), finding("amod:pear", OAK, 1, true), finding("zmod:Fig", MODDED, 1, true)));
        java.util.function.Supplier<List<String>> shown = () -> {
            host.text.clear();
            controller.render(0, 0);
            return host.text.stream().filter(line -> line.matches("[az]mod:\\w+")).distinct().limit(3).toList();
        };
        host.press("sort");
        assertEquals("Sort: Name", host.buttons.get("sort").label);
        assertEquals(List.of("amod:pear", "zmod:apple", "zmod:Fig"), shown.get());
        assertFalse(host.text.contains("2 recipes"));
        host.press("sort");
        assertEquals(List.of("amod:pear", "zmod:apple", "zmod:Fig"), shown.get());
        host.assertButtonLabelsFit();
        host.press("sort");
        assertTrue(shown.get().contains("zmod:apple"));
        assertTrue(host.text.contains("2 recipes"));
    }

    @Test
    void aReopenedMenuStartsOnTheLastTabWithTheSameSortOrder() {
        var view = new MatchPatchController.View();
        controller = new MatchPatchController(host, payload, view);
        controller.init(432, 270);
        host.press("sort");
        host.press("tab.recipes");
        controller = new MatchPatchController(host, payload, view);
        controller.init(432, 270);
        assertTrue(host.buttons.containsKey("output.plus"));
        assertEquals("Sort: Name", host.buttons.get("sort").label);
        controller = new MatchPatchController(host, payload);
        controller.init(432, 270);
        assertFalse(host.buttons.containsKey("output.plus"));
    }

    @Test
    void undoKeysLeaveThePatchAloneWhileTyping() {
        host.press("selectShown");
        host.typing = true;
        undoEdit();
        assertEquals(1, controller.stagedCount());
        host.typing = false;
        undoEdit();
        assertEquals(0, controller.stagedCount());
    }

    private boolean closes() {
        int before = host.closed;
        controller.keyPressed(256);
        return host.closed > before;
    }

    @Test
    void closingWarnsOnceEvenWhileTheServerIsWorking() {
        assertTrue(closes());
        host.press("selectShown");
        assertTrue(controller.hasUnsavedEdits());
        host.press("action.save_draft");
        assertFalse(closes());
        assertTrue(controller.statusMessage().contains("waiting for the server"));
        controller.onActionResponse(new ActionResponse(false, "Failed.", false, null));
        assertFalse(closes());
        host.press("action.save_draft");
        assertFalse(closes());
        assertTrue(closes());
    }

    @Test
    void anOldClientIsToldToUpdateButServerCommandsAreExempt() {
        var command = new ActionRequest(ActionType.UNDO, null, null, null, null, null);
        assertNull(command.conflict("new"));
        assertTrue(command.received().conflict("new").message().startsWith("Update Match & Patch"));
        var export = new ActionRequest(ActionType.EXPORT_PROJECT, null, null, null, null, null);
        assertNull(export.received().conflict("new"));
    }

    @Test
    void undoAfterApplyBringsBackTheTagItemsOfARewrite() {
        var old = payload.report();
        var group = old.duplicateGroups().get(0);
        var linked = new HardcodedRecipeFinding("fix", "test:a", "test", "minecraft:crafting_shaped", "test:a", 1,
                RECIPE, "forge:chairs", "wood", 1, "Reason.", true, group.id());
        var staged = new StagedChanges();
        staged.load(withReport(List.of(linked), null));
        staged.setRewrite(linked, true);
        var before = staged.plan();
        assertEquals(List.of(RECIPE), before.tagAdditions().get(0).items());
        // After the Apply, the scan no longer reports the rewritten recipe.
        staged.load(withReport(List.of(), before));
        assertEquals(before.tagAdditions(), staged.plan().tagAdditions());
        staged.setRewrite(linked, false);
        staged.setRewrite(linked, true);
        assertEquals(before.tagAdditions(), staged.plan().tagAdditions());
    }

    @Test
    void aRemovedTagItemStaysRemovedWhenItsRewriteIsActive() {
        var linked = new HardcodedRecipeFinding("fix", "test:a", "test", "minecraft:crafting_shaped", "test:a", 1,
                RECIPE, "forge:chairs", "wood", 1, "Reason.", true, payload.report().duplicateGroups().get(0).id());
        var staged = new StagedChanges();
        staged.load(withReport(List.of(linked), null));
        staged.setRewrite(linked, true);
        staged.load(withReport(List.of(), staged.plan()));
        var applied = staged.snapshot();
        staged.entries().stream().filter(entry -> entry.text().contains("#forge:chairs + ")).findFirst().orElseThrow().remove().run();
        assertEquals(List.of(), staged.plan().tagAdditions());
        assertFalse(staged.matchesActivePatch());
        staged.setRewrite(linked, true);
        assertEquals(List.of(), staged.plan().tagAdditions());
        staged.load(withReport(List.of(linked), staged.plan()));
        assertEquals(List.of(), staged.plan().tagAdditions());
        assertTrue(staged.matchesActivePatch());
        staged.restore(applied);
        assertEquals(1, staged.plan().tagAdditions().size());
    }

    @Test
    void addingAndRemovingAnOrdinaryTagItemLeavesNothingStaged() {
        var staged = new StagedChanges();
        staged.load(payload);
        var before = staged.snapshot();
        staged.setTag(TAG, List.of(MODDED), true);
        staged.entries().get(0).remove().run();
        assertEquals(before, staged.snapshot());
    }

    @Test
    void disabledRecipesDoNotCountAsUsingATag() {
        host.press("tab.recipes");
        host.press("recipe.disable");
        host.press("tab.items");
        controller.render(55, 55);
        assertEquals(List.of("This plank is missing its tag."), host.tooltip);
    }

    private OpenUiPayload withReport(List<HardcodedRecipeFinding> findings, PatchPlan active) {
        var old = payload.report();
        var report = new AuditReport(old.mcVersion(), old.loader(), old.tagNamespace(), old.summary(), List.of(),
                findings, old.duplicateGroups(), old.woodMatrix(), List.of(), List.of(), List.of());
        return new OpenUiPayload(report, new ApplyState(active, true, "world", "datapack", true, List.of()), null,
                payload.everyCompat(), payload.almostUnified(), true, "World", "datapack", payload.recipeGrids());
    }

    @Test
    void rowsShowOnlyLowScores() {
        open(List.of(finding("test:a", OAK, 0.92, true), finding("test:b", OAK, 0.92, true)));
        assertFalse(host.text.contains("92%"));
        open(List.of(finding("test:a", OAK, 0.92, true), finding("test:b", OAK, 0.7, true)));
        assertTrue(host.text.contains("70%"));
        assertFalse(host.text.contains("92%"));
        host.textBoxes.get("search").accept("test:a");
        host.text.clear();
        controller.render(0, 0);
        assertFalse(host.text.contains("92%"));
    }

    private OpenUiPayload withRevision(String revision) {
        return new OpenUiPayload(payload.report(), payload.applyState(), null, payload.everyCompat(), payload.almostUnified(),
                true, "World", "datapack", payload.recipeGrids(), true,
                dev.lasu.matchpatch.core.net.UiSyncPayload.Diagnostics.EMPTY, revision);
    }

    @Test
    void actionsCarryTheLatestRevisionTheServerSent() {
        controller = new MatchPatchController(host, withRevision("one"));
        controller.init(432, 270);
        host.press("selectShown");
        host.press("tab.draft");
        host.press("action.save_draft");
        var sent = dev.lasu.matchpatch.core.net.PayloadCodec.decodeGzip(
                dev.lasu.matchpatch.core.net.PayloadCodec.encodeGzip(host.request), ActionRequest.class);
        assertNull(sent.conflict("one"));
        assertFalse(sent.conflict("two").ok());
        controller.onActionResponse(new ActionResponse(true, "Draft saved.", false, null).withRevision("two"));
        host.press("action.apply");
        assertNull(host.request.conflict("two"));
        // A refusal brings no revision, so trying again is refused too.
        controller.onActionResponse(host.request.conflict("three"));
        host.press("action.apply");
        assertFalse(host.request.conflict("three").ok());
        assertNull(new ActionRequest(ActionType.EXPORT_PROJECT, null, null, null, null, null, "old").conflict("new"));
        assertNull(new ActionRequest(ActionType.UNDO, null, null, null, null, null).conflict("new"));
    }

    @Test
    void anExportFromAnOldScreenDoesNotMakeItCurrent() {
        controller = new MatchPatchController(host, withRevision("old"));
        controller.init(432, 270);
        var export = new ActionRequest(ActionType.EXPORT_PROJECT, null, null, null, null, "x", "old");
        controller.onActionResponse(export.answer(new ActionResponse(true, "Exported", false, null), "new"));
        host.press("selectShown");
        host.press("action.apply");
        assertFalse(host.request.conflict("new").ok());
    }

    @Test
    void warnsWhenTheDraftWasSavedForAnotherPatch() {
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(new PatchPlan.TagAddition(TAG, List.of(MODDED))),
                List.of(), List.of());
        var staged = new StagedChanges();
        staged.load(answer(null, new DraftState(plan, null, null, "datapack", 1, DraftState.baseOf(plan))));
        assertTrue(staged.draftOutdated());
        staged.load(answer(null, new DraftState(plan, null, null, "datapack", 1, DraftState.baseOf(null))));
        assertFalse(staged.draftOutdated());
        // An old draft without a base, and one that is already active, need no warning.
        staged.load(answer(null, new DraftState(plan, null, null, "datapack", 1)));
        assertFalse(staged.draftOutdated());
        staged.load(answer(plan, new DraftState(plan, null, null, "datapack", 1, DraftState.baseOf(null))));
        assertFalse(staged.draftOutdated());
    }

    @Test
    void aPartlyFailedResetStillWarnsAboutTheOldDraft() {
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(new PatchPlan.TagAddition(TAG, List.of(MODDED))),
                List.of(), List.of());
        host.press("tab.draft");
        host.press("action.reset");
        host.press("action.reset");
        controller.onActionResponse(new ActionResponse(false, "Config restore failed.", false,
                answer(null, new DraftState(plan, null, null, "datapack", 1, DraftState.baseOf(plan)))));
        host.text.clear();
        controller.render(0, 0);
        assertTrue(String.join(" ", host.text).contains("Config restore failed. This draft"), host.text.toString());
    }

    @Test
    void undoingConfigsDropsSettingsThatAreAlreadyRestored() {
        var staged = new StagedChanges();
        staged.load(withRevision("one"));
        staged.setWood("test", "fir", false);
        var next = withRevision("two");
        var off = new dev.lasu.matchpatch.core.config.EveryCompatState(true, true, Map.of("test", Map.of("fir", false)), Map.of());
        staged.companionsAnswered(new OpenUiPayload(next.report(), next.applyState(), null, off, next.almostUnified(), true,
                "World", "datapack", next.recipeGrids(), true), false);
        assertEquals(0, staged.total());
        // The same goes for a saved draft that holds them.
        staged.load(new OpenUiPayload(next.report(), next.applyState(), new DraftState(null,
                new dev.lasu.matchpatch.core.config.EveryCompatEdits(Map.of("test", Map.of("fir", false)), Map.of()), null,
                "datapack", 1), off, next.almostUnified(), true, "World", "datapack", next.recipeGrids(), true));
        assertEquals(0, staged.everyCompatCount());
    }

    @Test
    void undoingConfigsKeepsStagedSettings() {
        controller = new MatchPatchController(host, withRevision("one"));
        controller.init(432, 270);
        host.press("tab.wood");
        controller.mouseClicked(16, 60, 0);
        int staged = controller.stagedCount();
        assertTrue(staged > 0);
        host.press("tab.draft");
        host.press("action.undo_companion_config");
        controller.onActionResponse(new ActionResponse(true, "", false, withRevision("two")));
        assertEquals(staged, controller.stagedCount());
    }

    @Test
    void reviewListsRemovedTagItemsFirst() {
        var plan = new PatchPlan("1.20.1", "forge", "test", List.of(new PatchPlan.TagAddition(TAG, List.of(MODDED))),
                List.of(), List.of());
        var staged = new StagedChanges();
        staged.load(answer(plan, null));
        staged.setTag(TAG, List.of(MODDED), false);
        staged.setTag(TAG, List.of("test:elm", "test:ash"), true);
        var change = staged.review(Map.of()).changes().get(0);
        assertEquals(List.of("- " + MODDED, "+ test:elm", "+ test:ash"), change.details());
        assertTrue(change.after().contains("(+2, -1)"), change.after());
    }

    @Test
    void reviewMergesOnlySlotsThatChangeTheSameWay() {
        var grid = payload.recipeGrids().get(0);
        var staged = new StagedChanges();
        staged.load(payload);
        staged.setRewrite(payload.report().hardcodedRecipes().get(0), true);
        staged.setOutputCount(RECIPE, 3);
        var slots = new StagedChanges.Change(RECIPE + " / Slots 1, 2", OAK, "#" + TAG);
        var output = new StagedChanges.Change(RECIPE + " / Output", "x2", "x3");
        var merged = staged.review(Map.of(RECIPE, grid));
        assertEquals(2, merged.changes().size());
        assertTrue(merged.changes().containsAll(List.of(slots, output)));
        assertEquals(1, merged.directRecipes());
        staged.setSlot(RECIPE, 1, OAK, "item:" + MODDED);
        assertTrue(staged.review(Map.of(RECIPE, grid)).changes().containsAll(List.of(output,
                new StagedChanges.Change(RECIPE + " / Slot 1", OAK, "#" + TAG),
                new StagedChanges.Change(RECIPE + " / Slot 2", OAK, MODDED))));
    }

    @Test
    void largeReviewDeduplicatesTagUsersAndExcludesDisabledRecipes() {
        var grids = new HashMap<String, RecipeGridInfo>();
        var slots = Collections.nCopies(9, List.of("#" + TAG));
        for (int i = 0; i < 10_000; i++) {
            String id = "test:recipe_" + i;
            grids.put(id, new RecipeGridInfo(id, "minecraft:crafting_shaped", RECIPE, 1, slots, true));
        }
        var active = new PatchPlan("1.20.1", "forge", "test", List.of(), List.of(), List.of(),
                List.of("test:recipe_0"));
        var apply = new ApplyState(active, true, "world", "datapack", true, List.of());
        var staged = new StagedChanges();
        staged.load(new OpenUiPayload(payload.report(), apply, null, payload.everyCompat(), payload.almostUnified(),
                true, "World", "datapack", List.of()));
        staged.setTag(TAG, List.of(MODDED, "test:pine"), true);
        staged.setRemoved("test:recipe_1", true);
        staged.setOutputCount("test:recipe_2", 3);
        var review = staged.review(grids);
        assertEquals(2, review.directRecipes());
        assertEquals(9_997, review.tagRecipes());
        assertEquals(3, review.changes().size());
    }

    @Test
    void allTabsRenderAndNativeButtonsFitAtMinimumSize() {
        for (String tab : List.of("items", "recipes", "conflicts", "wood", "diagnose", "draft")) {
            host.press("tab." + tab);
            controller.render(20, 54);
            host.assertButtonLabelsFit();
        }
        assertFalse(controller.isBusy());
    }

    @Test
    void longApplyResultWrapsInsteadOfHidingTheConfirmation() {
        host.press("tab.items");
        host.press("selectShown");
        host.press("action.apply");
        String message = "Applied 2 files as datapack and reloaded. Confirmed 1/1 rewrites.";
        controller.onActionResponse(new ActionResponse(true, message, false, null));
        host.text.clear();
        controller.render(0, 0);
        String shown = String.join(" ", host.text);
        assertTrue(shown.contains("Confirmed 1/1"), shown);
        assertFalse(host.text.stream().anyMatch(line -> line.startsWith("Applied") && line.endsWith("...")), shown);
    }

    @Test
    void diagnoseRecipeHintAvoidsDuplicatingIdAndWoodDisambiguatesSameName() {
        var index = new DiagnosticIndex(payload, host);
        var recipeRows = index.search(RECIPE, DiagnosticIndex.Kind.RECIPE);
        assertEquals(1, recipeRows.size());
        assertEquals("2x crafting shaped", recipeRows.get(0).hint());

        var old = payload.report();
        var woods = new WoodMatrix(List.of(
                new WoodMatrix.WoodSet("ecologics:coconut", "ecologics", "Coconut", MODDED),
                new WoodMatrix.WoodSet("natures_spirit:coconut", "natures_spirit", "Coconut", MODDED)),
                old.woodMatrix().decorMods(), Map.of());
        var report = new AuditReport(old.mcVersion(), old.loader(), old.tagNamespace(), old.summary(),
                old.untaggedLookalikes(), old.hardcodedRecipes(), old.duplicateGroups(), woods,
                old.recipeCollisions(), old.brokenTags(), old.warnings());
        var next = new OpenUiPayload(report, payload.applyState(), null, payload.everyCompat(), payload.almostUnified(),
                true, "World", "datapack", payload.recipeGrids(), true);
        controller = new MatchPatchController(host, next);
        controller.init(432, 270);
        host.press("tab.wood");
        host.text.clear();
        controller.render(0, 0);
        assertTrue(host.text.contains("Coconut (ecologics)"), host.text.toString());
        assertTrue(host.text.contains("Coconut (natures_spirit)"), host.text.toString());
    }

    @Test
    void separatesConfigUndoAndRequiresExplicitCollisionConfirmation() {
        host.press("tab.draft");
        host.press("action.undo_companion_config");
        assertEquals(ActionType.UNDO_COMPANION_CONFIG, host.request.type());
        controller.onActionResponse(new ActionResponse(true, "Restored configs", false, null));
        host.press("action.undo");
        assertEquals(ActionType.UNDO, host.request.type());
        controller.onActionResponse(new ActionResponse(true, "Undid pack apply", false, null));

        host.press("tab.items");
        host.press("selectShown");
        host.press("action.apply");
        assertEquals(ActionType.APPLY, host.request.type());
        controller.onActionResponse(new ActionResponse(true, "New collision", false, null, true));
        host.assertButtonLabelsFit();
        host.press("action.apply");
        assertEquals(ActionType.CONFIRM_APPLY, host.request.type());
    }

    @Test
    void exactFluidAndTagSearchesSelectTheRightRegistryEntryFirst() {
        openMachine("forge", "create:mixing", "minecraft:air", """
                {"type":"create:mixing","ingredients":[{"fluid":"minecraft:lava","amount":100}],
                 "results":[{"fluid":"pack:tea","amount":100}]}
                """);
        controller.mouseClicked(SLOT_X, SLOT_Y, 0);
        host.textBoxes.get("slot.search").accept("minecraft:water");
        controller.mouseClicked(270, 132, 0);
        host.press("fluid.stage");
        controller.render(SLOT_X, SLOT_Y);
        assertTrue(host.tooltip.contains("minecraft:water"), host.tooltip.toString());
        controller.mouseClicked(SLOT_X, SLOT_Y, 0);
        host.textBoxes.get("slot.search").accept("#minecraft:water");
        controller.mouseClicked(270, 132, 0);
        host.press("fluid.stage");
        controller.render(SLOT_X, SLOT_Y);
        assertTrue(host.tooltip.contains("#minecraft:water"));
    }

    @Test
    void searchingForAnotherInputShowsTheRecipeWithoutOfferingAnUnrelatedBulkChange() {
        var slots = new ArrayList<>(payload.recipeGrids().get(0).slots3x3());
        slots.set(4, List.of(MODDED));
        var grid = new RecipeGridInfo(RECIPE, "minecraft:crafting_shaped", RECIPE, 2, slots, true);
        controller = new MatchPatchController(host, new OpenUiPayload(payload.report(), payload.applyState(), null,
                payload.everyCompat(), payload.almostUnified(), true, "World", "datapack", List.of(grid), false));
        controller.init(432, 270);
        host.press("tab.recipes");
        for (String search : List.of("fir planks", MODDED)) {
            host.textBoxes.get("search").accept(search);
            assertEquals(RECIPE, controller.selectedRecipeId());
            assertFalse(host.buttons.get("selectShown").active);
        }
        host.textBoxes.get("search").accept(OAK);
        assertTrue(host.buttons.get("selectShown").active);
    }

    @Test
    void searchingForAFluidPrioritizesItsProducerOverAnExistingConsumerSelection() {
        var use = UiSyncPayload.recipeGrid(new RecipeInfo("pack:fill", "pack", "create:filling", "pack:bottle",
                1, List.of(), """
                {"type":"create:filling","ingredients":[{"item":"pack:vial"},{"fluid":"pack:tea","amount":250}],
                 "results":[{"item":"pack:bottle"}]}
                """));
        var make = UiSyncPayload.recipeGrid(new RecipeInfo("pack:brew", "pack", "create:mixing", "minecraft:air",
                0, List.of(), """
                {"type":"create:mixing","ingredients":[{"fluid":"minecraft:water","amount":250}],
                 "results":[{"fluid":"pack:tea","amount":250}]}
                """));
        controller = new MatchPatchController(host, new OpenUiPayload(payload.report(), payload.applyState(), null,
                payload.everyCompat(), payload.almostUnified(), true, "World", "datapack", List.of(use, make), false));
        controller.init(432, 270);
        host.press("tab.recipes");
        host.textBoxes.get("search").accept("pack:fill");
        assertEquals("pack:fill", controller.selectedRecipeId());
        host.textBoxes.get("search").accept("pack:tea");
        assertEquals("pack:brew", controller.selectedRecipeId());
    }

    @Test
    void picksFluidTagsAndOutputsWithoutUsingItemIdsOrLosingTheFirstChange() {
        openMachine("fabric", "create:mixing", "minecraft:air", """
                {"type":"create:mixing","ingredients":[{"fluid":"minecraft:water","amount":27000,"nbt":{}},
                 {"tag":"minecraft:planks"}],"results":[{"fluid":"pack:tea","amount":54000}]}
                """);
        host.textBoxes.get("search").accept("minecraft:water");
        assertEquals("pack:drink", controller.selectedRecipeId());
        controller.render(SLOT_X, SLOT_Y);
        assertTrue(host.text.contains("Tea"));
        assertTrue(host.text.contains("54000 droplets"));
        assertTrue(host.text.contains("Click an item or fluid"));
        assertFalse(host.text.contains("x0"));
        assertTrue(host.tooltip.contains("Fluid input · 27000 droplets"));
        assertTrue(host.tooltip.contains("minecraft:water"));
        assertEquals("minecraft:water_bucket", host.icons.get("283,76"));
        assertFalse(host.buttons.get("output.plus").active);
        controller.mouseClicked(SLOT_X, SLOT_Y, 0);
        host.assertButtonLabelsFit();
        assertFalse(host.buttons.get("fluid.stage").active);
        assertFalse(host.buttons.get("action.save_draft").active);
        host.textBoxes.get("slot.search").accept("#");
        host.text.clear();
        controller.render(270, 132);
        assertTrue(host.text.contains("#c:water"));
        assertTrue(host.text.contains("1 fluid · Water"));
        assertTrue(host.tooltip.contains("1 fluid · minecraft:water"));
        assertTrue(host.text.stream().anyMatch(line -> line.startsWith("Original input · Water")));
        assertFalse(host.text.contains("#c:empty"));
        assertFalse(host.text.contains("#minecraft:planks"));
        controller.mouseClicked(270, 132, 0);
        for (String invalid : List.of("0", "", "-1", "12.5", "99999999999", "abc")) {
            host.textBoxes.get("fluid.amount").accept(invalid);
            assertFalse(host.buttons.get("fluid.stage").active);
            assertTrue(controller.keyPressed(257, 0, null));
            assertEquals(0, controller.stagedCount());
        }
        host.textBoxes.get("fluid.amount").accept("81000");
        host.press("fluid.stage");
        assertEquals(1, controller.stagedCount());
        controller.mouseClicked(362, 100, 0);
        host.textBoxes.get("slot.search").accept("#");
        host.text.clear();
        controller.render(270, 132);
        assertTrue(host.text.contains("No matching fluids."));
        host.textBoxes.get("slot.search").accept("lava");
        controller.mouseClicked(270, 132, 0);
        host.textBoxes.get("fluid.amount").accept("9000");
        assertTrue(controller.keyPressed(257, 0, null));
        assertEquals(2, controller.stagedCount());
        controller.render(362, 100);
        assertTrue(host.tooltip.contains("Fluid output · 9000 droplets"));
        assertTrue(host.tooltip.contains("minecraft:lava"));
        assertTrue(host.text.contains("Lava"));
        controller.mouseClicked(300, 164, 0);
        host.press("slot.reset");
        assertEquals(1, controller.stagedCount());
        undoEdit();
        assertEquals(2, controller.stagedCount());
        host.press("tab.draft");
        host.press("draft.review");
        host.text.clear();
        controller.render(60, 55);
        assertTrue(host.text.contains("1 recipe"));
        assertTrue(host.text.stream().anyMatch(line -> line.contains("Fluid input")), host.text.toString());
        assertTrue(host.text.contains("27000 Water -> "), host.text.toString());
        assertTrue(host.text.contains("81000 #water"), host.text.toString());
        host.press("action.save_draft");
        var changes = host.request.plan().recipeRewrites();
        assertEquals(new PatchPlan.FluidEdit(0, false, "minecraft:water", 27000, "#c:water", 81000),
                changes.get(0).fluid());
        assertEquals(new PatchPlan.FluidEdit(0, true, "pack:tea", 54000, "minecraft:lava", 9000),
                changes.get(1).fluid());
    }

    @Test
    void diagnoseKeepsFluidTagMembersSeparateFromItemsAndOpensMatchingRecipes() {
        openMachine("forge", "create:mixing", "minecraft:air", """
                {"type":"create:mixing","ingredients":[{"amount":250,"fluidTag":"c:water"},
                 {"amount":50,"fluidTag":"c:empty"}],"results":[{"fluid":"pack:tea","amount":300}]}
                """);
        host.press("tab.diagnose");
        host.textBoxes.get("search").accept("pack:drink");
        host.text.clear();
        controller.render(55, 55);
        assertTrue(String.join(" ", host.text).contains("Fluid output pack:tea · 300 mB"));
        assertFalse(String.join(" ", host.text).contains("minecraft:air"));
        assertTrue(String.join(" ", host.text).contains("No registered fluid"));
        for (int i = 0; i < DiagnosticIndex.Kind.values().length; i++) host.press("diagnose.kind");
        host.textBoxes.get("search").accept("minecraft:water");
        host.text.clear();
        controller.render(55, 55);
        assertTrue(host.text.contains("Used by pack:drink"));
        host.press("diagnose.action");
        assertEquals("pack:drink", controller.selectedRecipeId());
        assertEquals(0, controller.stagedCount());
    }

    @Test
    void fluidByproductCanChangeIndependentlyOfItemOutputAndUndo() {
        openMachine("forge", "create:emptying", "minecraft:glass_bottle", """
                {"type":"create:emptying","ingredients":[{"item":"pack:drink"}],
                 "results":[{"item":"minecraft:glass_bottle"},{"fluid":"pack:tea","amount":250}]}
                """);
        host.textBoxes.get("search").accept("create:emptying");
        controller.mouseClicked(310, 165, 0);
        host.textBoxes.get("fluid.amount").accept("350");
        controller.keyPressed(256);
        assertEquals(0, controller.stagedCount());
        controller.mouseClicked(310, 165, 0);
        host.textBoxes.get("fluid.amount").accept("350");
        host.press("fluid.stage");
        host.press("output.plus");
        assertEquals(2, controller.stagedCount());
        host.press("output.minus");
        assertEquals(1, controller.stagedCount());
        host.press("action.apply");
        var changes = host.request.plan().recipeRewrites();
        assertEquals(new PatchPlan.FluidEdit(1, true, "pack:tea", 250, "pack:tea", 350), changes.get(0).fluid());
    }

    @Test
    void machinePreviewShowsAmountsAndExplainsWhenNoRecipeSourceExists() {
        openMachine("forge", "mekanism:reaction", "minecraft:air", """
                {"type":"mekanism:reaction","itemInput":{"amount":2,"ingredient":{"item":"pack:leaf"}},
                 "fluidInput":{"amount":1000,"fluid":"minecraft:water"},"itemOutput":{"item":"pack:tea"}}
                """);
        host.textBoxes.get("search").accept("pack:tea");
        controller.render(SLOT_X, SLOT_Y);
        assertTrue(host.text.contains("Reaction · JSON preview"), host.text.toString());
        assertTrue(host.tooltip.contains("Requires 2 items"));
        assertTrue(host.tooltip.contains("Click to edit"));
        assertFalse(host.buttons.get("output.plus").active);
        openMachine("forge", "minecraft:crafting_shapeless", "pack:tea", null);
        controller.render(0, 0);
        assertTrue(String.join(" ", host.text).contains("No recipe JSON was found"));
        assertFalse(host.buttons.get("output.plus").active);
    }

    @Test
    void readOnlyPotionAndEmptySlotsCannotBeReplacedWithAnItem() {
        openMachine("forge", "create:filling", "pack:drink", """
                {"type":"create:filling","ingredients":[{"item":"pack:vial"},
                 {"amount":25,"fluid":"pack:tea","nbt":{"Potion":"pack:night"}}],"results":[{"item":"pack:drink"}]}
                """);
        host.textBoxes.get("search").accept("fluid");
        controller.render(SLOT_X + 18, SLOT_Y);
        assertTrue(host.tooltip.contains("Read only"));
        assertTrue(host.tooltip.contains("Fluid input · 25 mB"));
        controller.mouseClicked(SLOT_X + 18, SLOT_Y, 0);
        controller.mouseClicked(SLOT_X + 36, SLOT_Y, 0);
        controller.mouseClicked(300, 165, 0);
        assertFalse(host.textBoxes.containsKey("slot.search"));
        controller.mouseClicked(SLOT_X, SLOT_Y, 0);
        assertTrue(host.textBoxes.containsKey("slot.search"));
        assertFalse(host.textBoxes.containsKey("fluid.amount"));
    }

    private void openMachine(String loader, String type, String result, String raw) {
        var old = payload.report();
        var report = new AuditReport(old.mcVersion(), loader, old.tagNamespace(), old.summary(), List.of(),
                List.of(), List.of(), old.woodMatrix(), List.of(), List.of(), List.of());
        var fluids = new FluidCatalog(Map.of("minecraft:water", "minecraft:water_bucket",
                "minecraft:lava", "minecraft:lava_bucket", "pack:tea", "minecraft:air"),
                Map.of("c:water", List.of("minecraft:water"), "c:empty", List.of(),
                        "minecraft:water", List.of("minecraft:water", "pack:tea")));
        var diagnostics = new UiSyncPayload.Diagnostics(Map.of(), Map.of(), Map.of(), List.of(), List.of(), Map.of(), fluids);
        var grid = UiSyncPayload.recipeGrid(new RecipeInfo("pack:drink", "pack", type, result,
                result.equals("minecraft:air") ? 0 : 1, List.of(), raw));
        controller = new MatchPatchController(host, new OpenUiPayload(report, payload.applyState(), null,
                payload.everyCompat(), payload.almostUnified(), true, "World", "datapack", List.of(grid), false, diagnostics));
        controller.init(432, 270);
        host.press("tab.recipes");
        host.text.clear();
    }

    @Test
    void pickerStagesOneSlotAndTheStepperStagesOutputOnly() {
        host.press("tab.recipes");
        controller.render(SLOT_X, SLOT_Y);
        assertTrue(host.tooltip.contains("Click to edit"));
        assertTrue(controller.mouseClicked(SLOT_X, SLOT_Y, 0));
        host.assertButtonLabelsFit();
        assertTrue(host.textBoxes.containsKey("slot.search"));
        host.textBoxes.get("slot.search").accept("Fir Planks");
        controller.mouseClicked(270, 112, 0);
        assertTrue(host.buttons.get("slot.reset").active);
        host.press("slot.back");
        host.press("output.plus");
        host.press("action.save_draft");

        assertTrue(controller.isBusy());
        assertEquals(ActionType.SAVE_DRAFT, host.request.type());
        var rewrites = host.request.plan().recipeRewrites();
        assertEquals(2, rewrites.size());
        assertEquals(OAK, rewrites.get(0).fromItem());
        assertEquals("item:" + MODDED, rewrites.get(0).toTag());
        assertEquals(0, rewrites.get(0).slotIndex());
        assertNull(rewrites.get(1).fromItem());
        assertNull(rewrites.get(1).toTag());
        assertEquals(3, rewrites.get(1).outputCountOverride());
        controller.onActionResponse(new ActionResponse(true, "Saved", false, null));
        assertFalse(controller.isBusy());
    }

    @Test
    void recipePreviewCyclesThroughLiveAndNewlyStagedTagMembers() {
        controller.render(200, 53);
        assertTrue(host.tooltip.stream().anyMatch(line -> line.equals("Used by 1 recipe")));
        controller.mouseClicked(25, 53, 0);
        host.press("tab.recipes");

        controller.render(SLOT_X, SLOT_Y);
        assertEquals(OAK, host.icons.get("283,76"));
        host.time = 1200;
        controller.render(SLOT_X, SLOT_Y);
        assertEquals(MODDED, host.icons.get("283,76"));
        assertEquals(List.of("Fir Planks", MODDED, "Suggested: #" + TAG, "Click to edit"), host.tooltip);
        assertTrue(host.fills.contains("282,75,-22016")); // Gold slot border
    }

    @Test
    void pickerCanEditATagOrEmptySlotAndResetTheEdit() {
        host.press("tab.recipes");
        controller.mouseClicked(SLOT_X, SLOT_Y + 18, 0);
        host.textBoxes.get("slot.search").accept("#minecraft:planks");
        controller.mouseClicked(270, 112, 0);
        host.press("slot.reset");
        host.press("slot.back");
        controller.mouseClicked(SLOT_X + 36, SLOT_Y, 0);
        host.textBoxes.get("slot.search").accept("#minecraft:planks");
        controller.mouseClicked(270, 112, 0);
        host.press("action.save_draft");

        var rewrites = host.request.plan().recipeRewrites();
        assertEquals(1, rewrites.size());
        assertNull(rewrites.get(0).fromItem());
        assertEquals("#" + TAG, rewrites.get(0).toTag());
        assertEquals(2, rewrites.get(0).slotIndex());
    }

    @Test
    void multiResolutionScissorAndZeroHotLookup() {
        int[][] sizes = {{320, 240}, {427, 240}, {432, 270}, {640, 360}, {960, 540}};
        String[] tabs = {"tab.items", "tab.recipes", "tab.conflicts", "tab.wood", "tab.diagnose", "tab.draft"};
        for (int[] size : sizes) {
            int w = size[0], h = size[1];
            controller.init(w, h);
            for (String tab : tabs) {
                host.press(tab);
                if (tab.equals("tab.draft")) host.press("draft.review");
                controller.render(0, 0);
                assertEquals(0, host.scissorDepth, "Unbalanced scissor on " + tab + " at " + w + "x" + h);
                int lookupsBefore = host.registryLookups;
                controller.render(w / 2, h / 2);
                assertEquals(lookupsBefore, host.registryLookups,
                        "Per-frame registry scan on " + tab + " at " + w + "x" + h);
                assertEquals(0, host.scissorDepth, "Unbalanced scissor on 2nd frame " + tab);
                var list = new ArrayList<>(host.buttons.entrySet());
                for (int i = 0; i < list.size(); i++) {
                    var a = list.get(i).getValue();
                    String idA = list.get(i).getKey() + "@" + w + "x" + h;
                    assertTrue(a.x >= 0 && a.y >= 0 && a.x + a.width <= w && a.y + a.height <= h,
                            "Out of bounds: " + idA + " (" + a.x + "," + a.y + "," + a.width + "x" + a.height + ")");
                    if (w >= 427) {
                        assertTrue(host.textWidth(a.label) <= a.width - 8,
                                "Button label too tight: " + idA + " '" + a.label + "' w=" + a.width);
                    }
                    for (int j = i + 1; j < list.size(); j++) {
                        var b = list.get(j).getValue();
                        boolean overlap = a.x < b.x + b.width && a.x + a.width > b.x
                                && a.y < b.y + b.height && a.y + a.height > b.y;
                        assertFalse(overlap, "Overlapping buttons: " + idA + " and " + list.get(j).getKey());
                    }
                }
            }
        }
    }

    private static final class FakeUiHost implements UiHost {
        private static final class Button {
            int x, y, width, height;
            String label;
            boolean active;
            Runnable click;
        }

        final Map<String, Button> buttons = new HashMap<>();
        final Map<String, Consumer<String>> textBoxes = new HashMap<>();
        final Map<String, String> icons = new HashMap<>();
        final Map<String, String> names = new HashMap<>(Map.of(MODDED, "Fir Planks"));
        final List<String> text = new ArrayList<>();
        final List<String> fills = new ArrayList<>();
        List<String> tooltip = List.of();
        ActionRequest request;
        String focused;
        String clipboard;
        long time;
        int scissorDepth;
        int registryLookups;
        boolean shift;
        boolean typing;
        int closed;

        void press(String id) {
            Button button = buttons.get(id);
            assertNotNull(button, id);
            assertTrue(button.active, id);
            button.click.run();
        }

        void assertButtonLabelsFit() {
            buttons.forEach((id, button) -> {
                assertTrue(textWidth(button.label) + 8 <= button.width, id);
                assertFalse(button.label.endsWith("..."), id);
                assertTrue(button.x >= 0 && button.x + button.width <= 432, id);
                assertTrue(button.y >= 0 && button.y + button.height <= 270, id);
            });
        }

        @Override public void fill(int x1, int y1, int x2, int y2, int argb) { fills.add(x1 + "," + y1 + "," + argb); }
        @Override public void drawString(String text, int x, int y, int argb, boolean shadow) { this.text.add(text); }
        @Override public int textWidth(String text) { return text.codePointCount(0, text.length()) * 6; }
        @Override public void renderItem(String itemId, int x, int y) { icons.put(x + "," + y, itemId); }
        @Override public void renderTooltip(List<String> lines, int mouseX, int mouseY) { tooltip = List.copyOf(lines); }
        @Override public void enableScissor(int x1, int y1, int x2, int y2) { scissorDepth++; }
        @Override public void disableScissor() { scissorDepth--; }
        @Override public void playClickSound() {}
        @Override public String itemDisplayName(String itemId) { return names.getOrDefault(itemId, itemId); }
        @Override public List<String> tagItemIds(String tagId) { registryLookups++; return TAG.equals(tagId) ? List.of(OAK) : List.of(); }
        @Override public List<String> allItemIds() { registryLookups++; return List.of(OAK, MODDED, RECIPE); }
        @Override public List<String> allTagIds() { registryLookups++; return List.of(TAG); }
        @Override public void clearWidgets() { buttons.clear(); textBoxes.clear(); }

        @Override
        public void addButton(String id, int x, int y, int w, int h, String label, boolean active, Runnable onClick) {
            var button = new Button();
            button.x = x;
            button.y = y;
            button.width = w;
            button.height = h;
            button.label = label;
            button.active = active;
            button.click = onClick;
            assertNull(buttons.put(id, button));
        }

        @Override public void addTextBox(String id, int x, int y, int w, int h, String hint, String value,
                                         Consumer<String> onChange) { textBoxes.put(id, onChange); }
        @Override public void setButtonLabel(String id, String label) { buttons.get(id).label = label; }
        @Override public void setButtonActive(String id, boolean active) { buttons.get(id).active = active; }
        @Override public void setTextBoxValue(String id, String value) { textBoxes.get(id).accept(value); }
        @Override public void focusTextBox(String id) { focused = id; }
        @Override public boolean isTextBoxFocused() { return typing; }
        @Override public boolean isShiftDown() { return shift; }
        @Override public void copyToClipboard(String text) { clipboard = text; }
        @Override public void sendAction(ActionRequest request) { this.request = request; }
        @Override public void closeScreen() { closed++; }
        @Override public long nowMillis() { return time; }
    }
}
