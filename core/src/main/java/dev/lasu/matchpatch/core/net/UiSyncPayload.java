package dev.lasu.matchpatch.core.net;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.LoadDiagnostics;
import dev.lasu.matchpatch.core.analyze.RecipeConditions;
import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.AlmostUnifiedState;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.config.EveryCompatState;
import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.FluidCatalog;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.MachineItems;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeJsonIngredients;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.server.ApplyState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class UiSyncPayload {
    private static final int SIZE = 3;
    private static final int SLOTS = SIZE * SIZE;
    private static final int CENTER = 4;
    private static final Set<String> SINGLE_INPUT = Set.of("minecraft:smelting", "minecraft:blasting",
            "minecraft:smoking", "minecraft:campfire_cooking", "minecraft:stonecutting");
    private static final Set<String> CRAFTING = Set.of("minecraft:crafting_shaped", "minecraft:crafting_shapeless");
    /** Wrappers used by loader ingredients such as compounds, intersections and differences. */
    private static final List<String> NESTED = List.of("items", "children", "ingredients", "ingredient", "base");

    public enum ActionType {
        APPLY, CONFIRM_APPLY, SAVE_DRAFT, CLEAR_DRAFT, UNDO, UNDO_COMPANION_CONFIG, RESET,
        SAVE_COMPANION_CONFIG, EXPORT_PROJECT, IMPORT_PROJECT
    }

    /** Omitted on ordinary crafting grids and older payloads. */
    public record RecipeHints(boolean missingSource, boolean inferredOutput, int firstInputCount) {}

    /** Slots run left to right, top to bottom. Each one lists candidate item IDs or #tags, and is empty when blank. */
    public record RecipeGridInfo(String recipeId, String recipeType, String outputItemId, int outputCount,
                                 List<List<String>> slots3x3, boolean shaped, Boolean editableInputs,
                                 Boolean editableOutput, Integer maxOutput, List<RecipeFluids.Stack> fluids,
                                 Integer lockedSlots, RecipeHints hints) {
        public RecipeGridInfo(String recipeId, String recipeType, String outputItemId, int outputCount,
                              List<List<String>> slots3x3, boolean shaped, Boolean editableInputs,
                              Boolean editableOutput, Integer maxOutput) {
            this(recipeId, recipeType, outputItemId, outputCount, slots3x3, shaped, editableInputs, editableOutput,
                    maxOutput, List.of(), null, null);
        }

        public RecipeGridInfo(String recipeId, String recipeType, String outputItemId, int outputCount,
                              List<List<String>> slots3x3, boolean shaped) {
            this(recipeId, recipeType, outputItemId, outputCount, slots3x3, shaped, null, null, null);
        }

        public RecipeGridInfo(String recipeId, String recipeType, String outputItemId, int outputCount,
                              List<List<String>> slots3x3, boolean shaped, Boolean editableInputs,
                              Boolean editableOutput) {
            this(recipeId, recipeType, outputItemId, outputCount, slots3x3, shaped, editableInputs, editableOutput, null);
        }

        /** The largest output count Minecraft accepts: the result's max stack size (64 when unknown). */
        public int outputLimit() {
            return maxOutput == null || maxOutput <= 0 ? 64 : Math.max(maxOutput, outputCount);
        }

        public boolean missingSource() { return hints != null && hints.missingSource(); }
        public boolean inferredOutput() { return hints != null && hints.inferredOutput(); }
        public int inputCount(int slot) {
            return hints != null && slot == 0 ? Math.max(1, hints.firstInputCount()) : 1;
        }

        /** Each set bit protects a constrained ingredient, a fluid or an unavailable insertion position. */
        public boolean canEditItem(int slot) {
            return slot >= 0 && slot < SLOTS && !Boolean.FALSE.equals(editableInputs)
                    && (lockedSlots == null || (lockedSlots & (1 << slot)) == 0);
        }

        public RecipeFluids.Stack inputFluid(int slot) {
            for (var fluid : fluids) if (!fluid.output() && slot >= 0 && fluid.slot() == slot) return fluid;
            return null;
        }

        public RecipeFluids.Stack primaryFluid() {
            if (outputItemId != null && !outputItemId.equals("minecraft:air") && outputCount > 0) return null;
            for (var fluid : fluids) if (fluid.output()) return fluid;
            return null;
        }

        public RecipeGridInfo {
            if (slots3x3 == null || slots3x3.size() != SLOTS) {
                throw new IllegalArgumentException("A recipe grid needs " + SLOTS + " slots");
            }
            slots3x3 = slots3x3.stream().map(List::copyOf).toList();
            fluids = fluids == null ? List.of() : List.copyOf(fluids);
        }
    }

    /** Supplemental evidence only. Ordinary grids may show the original recipe for editing. */
    public record Diagnostics(Map<String, List<String>> overrides, Map<String, List<String>> nestedTags,
                              Map<String, List<String>> brokenTags, List<String> skippedRecipes,
                              List<String> messages, Map<String, RecipeGridInfo> liveEdits, FluidCatalog fluids) {
        public static final Diagnostics EMPTY = new Diagnostics(Map.of(), Map.of(), Map.of(), List.of(), List.of(), Map.of());

        public Diagnostics(Map<String, List<String>> overrides, Map<String, List<String>> nestedTags,
                           Map<String, List<String>> brokenTags, List<String> skippedRecipes,
                           List<String> messages, Map<String, RecipeGridInfo> liveEdits) {
            this(overrides, nestedTags, brokenTags, skippedRecipes, messages, liveEdits, FluidCatalog.UNKNOWN);
        }

        public Diagnostics {
            fluids = fluids == null ? FluidCatalog.UNKNOWN : fluids;
        }

        public static Diagnostics gather(RegistrySnapshot live, ApplyState state, java.nio.file.Path game,
                                         Map<String, List<String>> overrides) {
            var changed = new LinkedHashSet<String>();
            var grids = new HashMap<String, RecipeGridInfo>();
            if (state.plan() != null) {
                state.plan().recipeRewrites().forEach(r -> changed.add(r.recipeId()));
                var conditions = new RecipeConditions(live);
                live.recipes().stream().filter(r -> changed.contains(r.id()))
                        .forEach(r -> grids.put(r.id(), recipeGrid(r, null, conditions)));
            }
            return new Diagnostics(overrides, live.nestedTags(), live.brokenTags(), live.skippedRecipes(),
                    LoadDiagnostics.inspect(game), grids, live.fluids());
        }
    }

    public record OpenUiPayload(AuditReport report, ApplyState applyState, DraftState draft,
                                EveryCompatState everyCompat, AlmostUnifiedState almostUnified,
                                boolean kubeJsInstalled, String targetDescription, String packFormat,
                                List<RecipeGridInfo> recipeGrids, boolean canUndoCompanionConfig, Diagnostics diagnostics,
                                String revision) {
        public OpenUiPayload(AuditReport report, ApplyState applyState, DraftState draft,
                             EveryCompatState everyCompat, AlmostUnifiedState almostUnified,
                             boolean kubeJsInstalled, String targetDescription, String packFormat,
                             List<RecipeGridInfo> recipeGrids, boolean canUndoCompanionConfig, Diagnostics diagnostics) {
            this(report, applyState, draft, everyCompat, almostUnified, kubeJsInstalled, targetDescription,
                    packFormat, recipeGrids, canUndoCompanionConfig, diagnostics, null);
        }

        public OpenUiPayload(AuditReport report, ApplyState applyState, DraftState draft,
                             EveryCompatState everyCompat, AlmostUnifiedState almostUnified,
                             boolean kubeJsInstalled, String targetDescription, String packFormat,
                             List<RecipeGridInfo> recipeGrids, boolean canUndoCompanionConfig) {
            this(report, applyState, draft, everyCompat, almostUnified, kubeJsInstalled, targetDescription,
                    packFormat, recipeGrids, canUndoCompanionConfig, Diagnostics.EMPTY);
        }

        public OpenUiPayload(AuditReport report, ApplyState applyState, DraftState draft,
                             EveryCompatState everyCompat, AlmostUnifiedState almostUnified,
                             boolean kubeJsInstalled, String targetDescription, String packFormat,
                             List<RecipeGridInfo> recipeGrids) {
            this(report, applyState, draft, everyCompat, almostUnified, kubeJsInstalled, targetDescription,
                    packFormat, recipeGrids, false);
        }

        public OpenUiPayload {
            if (diagnostics == null) diagnostics = Diagnostics.EMPTY;
            recipeGrids = recipeGrids == null ? List.of() : List.copyOf(recipeGrids);
        }
    }

    public record ActionRequest(ActionType type, PatchPlan plan, EveryCompatEdits everyCompatEdits,
                                AlmostUnifiedEdits almostUnifiedEdits, String format, String projectName,
                                String revision) {
        /** Commands carry no revision: they act on whatever is active. */
        public ActionRequest(ActionType type, PatchPlan plan, EveryCompatEdits everyCompatEdits,
                             AlmostUnifiedEdits almostUnifiedEdits, String format, String projectName) {
            this(type, plan, everyCompatEdits, almostUnifiedEdits, format, projectName, null);
        }

        /** The same request from a client. Clients before 0.1.1 send no revision, so theirs never counts as current. */
        public ActionRequest received() {
            return revision != null ? this
                    : new ActionRequest(type, plan, everyCompatEdits, almostUnifiedEdits, format, projectName, "");
        }

        /** A refusal when the server state changed after the sender's screen loaded, or null. Exports change nothing. */
        public ActionResponse conflict(String current) {
            if (revision == null || type == ActionType.EXPORT_PROJECT || revision.equals(current)) return null;
            if (revision != null && revision.isEmpty()) {
                return new ActionResponse(false, "Update Match & Patch on this client to the server's version.", false, null);
            }
            return new ActionResponse(false, "The patch, draft or settings changed after you opened this screen. "
                    + "Export your edits to keep them, then reopen /mp.", false, null);
        }

        /** Tells the sender the new revision, except after an export, which leaves a stale screen as stale as before. */
        public ActionResponse answer(ActionResponse response, String current) {
            return type == ActionType.EXPORT_PROJECT ? response : response.withRevision(current);
        }
    }

    public record ActionResponse(boolean ok, String message, boolean restartRequired,
                                 OpenUiPayload refreshedPayload, boolean confirmApply, String revision) {
        public ActionResponse(boolean ok, String message, boolean restartRequired, OpenUiPayload refreshedPayload) {
            this(ok, message, restartRequired, refreshedPayload, false);
        }

        public ActionResponse(boolean ok, String message, boolean restartRequired, OpenUiPayload refreshedPayload,
                              boolean confirmApply) {
            this(ok, message, restartRequired, refreshedPayload, confirmApply, null);
        }

        public ActionResponse withRevision(String revision) {
            return new ActionResponse(ok, message, restartRequired, refreshedPayload, confirmApply, revision);
        }
    }

    private record Grid(List<List<String>> slots, boolean shaped, boolean editableInputs, int locked) {}

    private UiSyncPayload() {}

    /** Extracts only the recipes that the report refers to, so the client does not need the registry snapshot. */
    public static List<RecipeGridInfo> buildRecipeGrids(RegistrySnapshot snapshot, AuditReport report) {
        return buildRecipeGrids(snapshot, report, null);
    }

    /**
     * Use the applier's export snapshot to show pre-patch ingredients and counts for already-applied edits.
     * Include the current plan so those recipes stay visible after their audit findings are resolved.
     */
    public static List<RecipeGridInfo> buildRecipeGrids(RegistrySnapshot snapshot, AuditReport report, PatchPlan plan) {
        var ids = new LinkedHashSet<String>();
        report.hardcodedRecipes().forEach(finding -> ids.add(finding.recipeId()));
        report.recipeCollisions().forEach(finding -> {
            ids.add(finding.recipeA());
            ids.add(finding.recipeB());
        });
        if (plan != null) {
            plan.recipeRewrites().forEach(rewrite -> ids.add(rewrite.recipeId()));
        }
        Map<String, Integer> stacks = new HashMap<>();
        snapshot.items().forEach(item -> stacks.put(item.id(), item.maxStackSize()));
        // Flagged recipes first, then every other one so players can search, edit or disable any recipe.
        Map<String, RecipeInfo> recipes = new HashMap<>();
        snapshot.recipes().stream().sorted(java.util.Comparator.comparing(RecipeInfo::id)).forEach(recipe -> {
            recipes.put(recipe.id(), recipe);
            ids.add(recipe.id());
        });
        var result = new ArrayList<RecipeGridInfo>();
        var conditions = new RecipeConditions(snapshot);
        for (String id : ids) {
            RecipeInfo recipe = recipes.get(id);
            if (recipe != null) {
                RecipeGridInfo grid = recipeGrid(recipe, stacks.get(recipe.resultItem()), conditions);
                if (!DatapackExporter.outputCountEditable(recipe.type(), snapshot.loader())) {
                    grid = new RecipeGridInfo(grid.recipeId(), grid.recipeType(), grid.outputItemId(), grid.outputCount(),
                            grid.slots3x3(), grid.shaped(), grid.editableInputs(), false, grid.maxOutput(),
                            grid.fluids(), grid.lockedSlots(), grid.hints());
                }
                result.add(grid);
            }
        }
        return List.copyOf(result);
    }

    public static RecipeGridInfo recipeGrid(RecipeInfo recipe) {
        return recipeGrid(recipe, null);
    }

    public static RecipeGridInfo recipeGrid(RecipeInfo recipe, Integer maxOutput) {
        return recipeGrid(recipe, maxOutput, null);
    }

    public static RecipeGridInfo recipeGrid(RecipeInfo recipe, Integer maxOutput, RecipeConditions conditions) {
        Grid grid = null;
        boolean output = false;
        MachineItems.Preview preview = null;
        int firstCount = 1;
        List<RecipeFluids.Stack> fluids = List.of();
        if (recipe.rewritable()) {
            try {
                JsonElement json = JsonParser.parseString(recipe.rawJson());
                JsonObject active = json.isJsonObject() ? json.getAsJsonObject() : null;
                if (active != null && "forge:conditional".equals(string(active.get("type")))) {
                    active = conditions == null ? null : conditions.editableRecipe(active, recipe.type());
                }
                if (active != null) {
                    var input = MachineItems.input(active, recipe.type());
                    if (input == null) {
                        grid = parse(active);
                    } else {
                        var slots = blank();
                        slots.set(0, candidates(input.selector()));
                        firstCount = input.count();
                        // Only the named item field exists. The other eight cells are never insertion points.
                        grid = new Grid(slots, false, true, (1 << SLOTS) - 2);
                    }
                    fluids = conditions == null ? RecipeFluids.read(active, recipe.type())
                            : conditions.previewFluids(active, recipe.type());
                    output = DatapackExporter.hasItemOutput(active, recipe);
                    if (recipe.resultItem() == null || "minecraft:air".equals(recipe.resultItem())) {
                        preview = MachineItems.preview(active, recipe.type());
                    }
                }
            } catch (JsonParseException ignored) {
                // The live ingredients below still describe the recipe.
            }
        }
        if (grid == null || (grid.slots().stream().allMatch(List::isEmpty)
                && (!grid.editableInputs() || fluids.stream().noneMatch(f -> !f.output() && f.slot() >= 0)))) {
            grid = fallback(recipe);
        }
        var hints = !recipe.rewritable() || preview != null || firstCount > 1
                ? new RecipeHints(!recipe.rewritable(), preview != null, firstCount) : null;
        return new RecipeGridInfo(recipe.id(), recipe.type(), preview == null ? recipe.resultItem() : preview.item(),
                preview == null ? recipe.resultCount() : preview.count(),
                grid.slots(), grid.shaped(), grid.editableInputs() ? null : false, output ? null : false,
                maxOutput == null || maxOutput == 64 ? null : maxOutput, fluids, grid.locked() == 0 ? null : grid.locked(), hints);
    }

    private static Grid parse(JsonObject json) {
        JsonElement pattern = json.get("pattern");
        JsonElement key = json.get("key");
        if (pattern != null && pattern.isJsonArray() && key != null && key.isJsonObject()) {
            return shaped(pattern, key.getAsJsonObject());
        }
        List<List<String>> slots = blank();
        JsonElement ingredients = json.get("ingredients");
        int locked = 0;
        if (ingredients != null && ingredients.isJsonArray()) {
            int slot = 0;
            for (JsonElement ingredient : ingredients.getAsJsonArray()) {
                if (slot == SLOTS) {
                    break;
                }
                if (!RecipeJsonIngredients.simpleSlot(ingredient)) locked |= 1 << slot;
                slots.set(slot++, candidates(ingredient));
            }
            if (!RecipeJsonIngredients.canAppendItem(json)) {
                for (; slot < SLOTS; slot++) locked |= 1 << slot;
            }
        } else {
            slots.set(CENTER, candidates(json.get("ingredient")));
            if (!RecipeJsonIngredients.simpleSlot(json.get("ingredient"))) locked |= 1 << CENTER;
        }
        boolean editable = ingredients != null && ingredients.isJsonArray()
                ? ingredients.getAsJsonArray().size() <= SLOTS : json.has("ingredient");
        return new Grid(slots, false, editable, locked);
    }

    private static Grid shaped(JsonElement pattern, JsonObject key) {
        List<List<String>> slots = blank();
        int y = 0;
        int locked = 0;
        for (JsonElement element : pattern.getAsJsonArray()) {
            String row = string(element);
            // Larger modded grids cannot be shown as 3x3 without misplacing ingredients.
            if (row == null || y == SIZE || row.length() > SIZE) {
                return null;
            }
            for (int x = 0; x < row.length(); x++) {
                if (row.charAt(x) != ' ') {
                    var ingredient = key.get(String.valueOf(row.charAt(x)));
                    if (!RecipeJsonIngredients.simpleSlot(ingredient)) locked |= 1 << (y * SIZE + x);
                    slots.set(y * SIZE + x, candidates(ingredient));
                }
            }
            y++;
        }
        return new Grid(slots, true, true, locked);
    }

    private static Grid fallback(RecipeInfo recipe) {
        List<List<String>> slots = blank();
        String type = recipe.type() == null ? "" : recipe.type();
        int slot = 0;
        for (IngredientRef ingredient : recipe.ingredients()) {
            if (!"item".equals(ingredient.kind()) && !"tag".equals(ingredient.kind())) continue;
            String value = "tag".equals(ingredient.kind()) ? tag(ingredient.value()) : resourceId(ingredient.value());
            if (SINGLE_INPUT.contains(type)) {
                // A single input can only have several ingredients when they are alternatives.
                var alternatives = new ArrayList<>(slots.get(CENTER));
                alternatives.add(value);
                slots.set(CENTER, alternatives);
                continue;
            }
            // Crafting ingredients are counted across slots, while machines take the count from one slot.
            int copies = CRAFTING.contains(type) ? Math.max(1, ingredient.count()) : 1;
            for (int i = 0; i < copies && slot < SLOTS; i++) {
                slots.set(slot++, List.of(value));
            }
        }
        return new Grid(slots, false, false, 0);
    }

    private static List<String> candidates(JsonElement ingredient) {
        var result = new LinkedHashSet<String>();
        collect(ingredient, result);
        result.remove("minecraft:air");
        return List.copyOf(result);
    }

    private static void collect(JsonElement element, Set<String> output) {
        if (element == null) {
            return;
        }
        if (element.isJsonArray()) {
            element.getAsJsonArray().forEach(option -> collect(option, output));
        } else if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            if (RecipeJsonIngredients.nonItem(object)) return;
            String item = string(object.get("item"));
            String tag = string(object.get("tag"));
            if (item != null) {
                output.add(resourceId(item));
            }
            if (tag != null) {
                output.add(tag(tag));
            }
            if (item == null && tag == null) {
                NESTED.forEach(field -> collect(object.get(field), output));
            }
        } else {
            String id = string(element);
            if (id != null && !id.isBlank()) {
                output.add(id.startsWith("#") ? tag(id) : resourceId(id));
            }
        }
    }

    private static List<List<String>> blank() {
        return new ArrayList<>(Collections.nCopies(SLOTS, List.of()));
    }

    private static String tag(String id) {
        return "#" + resourceId(id.startsWith("#") ? id.substring(1) : id);
    }

    private static String resourceId(String id) {
        return id.contains(":") ? id : "minecraft:" + id;
    }

    private static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }
}
