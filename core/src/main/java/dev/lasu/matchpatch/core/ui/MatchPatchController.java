package dev.lasu.matchpatch.core.ui;

import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.DuplicateGroup;
import dev.lasu.matchpatch.core.analyze.HardcodedRecipeFinding;
import dev.lasu.matchpatch.core.analyze.RecipeCollisionFinding;
import dev.lasu.matchpatch.core.analyze.WoodMatrix;
import dev.lasu.matchpatch.core.config.AlmostUnifiedConfig;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.RecipeGridInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Owns shared screen state and custom drawing. The host owns native widgets and their input dispatch. */
public final class MatchPatchController {
    private final UiHost host;
    private int width;
    private int height;
    private static final int ROW = 22;
    private static final int LINE = 10;
    private static final int CHECKBOX_AREA = 15;
    private static final int GROUP_INDENT = 12;
    private static final int FLUID_ROW = 14;
    private static final int RECIPE_WIDTH = 126;
    private static final int RECIPE_HEIGHT = 64;
    /** Vanilla scrolls a label that comes within 2px of either edge, so keep 4px free on both sides. */
    private static final int LABEL_PADDING = 8;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFFA8A8A8;
    private static final int GREEN = 0xFF55FF55;
    private static final int RED = 0xFFFF6B6B;
    private static final int GOLD = 0xFFFFAA00;
    private static final int AQUA = 0xFF7FD4FF;
    private static final int AMBER = 0xFFD2A860;

    private static final String EC_DISABLE_WARNING = "Disabled entries hide from tabs/recipes after restart";
    private static final String NO_SOURCE = "No editable source.";
    private static final String DEDICATED_WARNING =
            "Dedicated server: copy config/ changes to clients before restarting or clients will be kicked.";
    private static final Pattern ITEM_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Set<String> COOKING_TYPES =
            Set.of("smelting", "smoking", "blasting", "campfire_cooking");

    private enum Tab { ITEMS, RECIPES, CONFLICTS, WOOD, DIAGNOSE, DRAFT }
    private enum Sort {
        FOUND("Sort"), NAME("Sort: Name"), MOD("Sort: Mod");

        private final String label;

        Sort(String label) {
            this.label = label;
        }

        private Sort next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    /** What a reopened menu starts with. */
    public static final class View {
        private Tab tab = Tab.ITEMS;
        private Sort sort = Sort.FOUND;
    }

    /** Lasts until the game closes. */
    public static final View REMEMBERED = new View();

    /** An untagged item or a broken tag. The values are empty when there is no known fix. */
    private record TagRow(String icon, String title, Double confidence, String reason,
                          String tag, List<String> values) {}

    private sealed interface RecipeListRow permits RecipeHeader, RecipeRow {
        String id();
    }

    /** Heads the recipes that share one suggested replacement. */
    private record RecipeHeader(String id, String item, String tag, List<HardcodedRecipeFinding> findings)
            implements RecipeListRow {}

    private record RecipeRow(String id, String result, HardcodedRecipeFinding finding) implements RecipeListRow {}
    private record PickerRow(String id, String name) {}
    private record SlotBox(int index, int x, int y) {}

    private sealed interface ConflictRow permits ConflictHeader, CollisionRow, GroupRow {}

    /** Recipes that all accept the same input, with one finding for every pair of them. */
    private record Clash(String input, List<Clashing> recipes, List<RecipeCollisionFinding> findings) {}

    private record Clashing(String recipe, String result, String mod) {}

    private record ConflictHeader(Clash clash) implements ConflictRow {}

    private record CollisionRow(Clash clash, Clashing self) implements ConflictRow {
        String recipe() {
            return self.recipe();
        }
    }

    private record GroupRow(DuplicateGroup group) implements ConflictRow {}

    /** One line of the review. The icon is an item ID, a #tag or null, and the details keep the full IDs. */
    private record ReviewRow(String icon, String title, String before, String after, List<String> details) {}

    /** A null name toggles every entry of the mod. */
    private record EntryRow(String mod, String name, String label) {}

    private final StagedChanges staged = new StagedChanges();
    private final Map<Tab, String> searches = new EnumMap<>(Tab.class);
    private final Map<String, RecipeGridInfo> grids = new LinkedHashMap<>();
    private final Map<String, List<String>> tagIcons = new HashMap<>();
    private final Map<String, List<String>> recipeHints = new HashMap<>();
    private final Map<String, String> displayNames = new HashMap<>();
    private Map<String, List<String>> stagedMembers = Map.of();
    private List<PickerRow> pickerCatalog;
    private final ScrollList<TagRow> itemList = new ScrollList<>(ROW);
    private final ScrollList<RecipeListRow> recipeList = new ScrollList<>(ROW);
    private final ScrollList<PickerRow> pickerList = new ScrollList<>(ROW);
    private final ScrollList<RecipeFluids.Stack> fluidList = new ScrollList<>(FLUID_ROW);
    private final ScrollList<ConflictRow> conflictList = new ScrollList<>(ROW);
    private final ScrollList<DuplicateGroup.Item> groupList = new ScrollList<>(ROW);
    private final ScrollList<WoodMatrix.WoodSet> woodList = new ScrollList<>(18);
    private final ScrollList<EntryRow> entryList = new ScrollList<>(14);
    private DiagnosticIndex diagnostics;
    private DiagnosticIndex.Row inspected;
    private DiagnosticIndex.Kind diagnosticKind;
    private final ScrollList<DiagnosticIndex.Row> diagnosticsList = new ScrollList<>(ROW);
    private final ScrollList<String> evidenceList = new ScrollList<>(12);
    private Widget inspectAction;
    private boolean reviewing;
    private StagedChanges.Review review;
    private final ScrollList<ReviewRow> reviewList = new ScrollList<>(ROW);
    private final ScrollList<StagedChanges.Entry> stagedList = new ScrollList<>(18);

    private OpenUiPayload payload;
    private final View view;
    private Tab tab;
    private TagRow selectedItem;
    /** The last toggled row, where a Shift+click range starts. */
    private Object anchor;
    private RecipeRow selectedRecipe;
    private final Set<HardcodedRecipeFinding> grouped = new HashSet<>();
    /** The second line of a recipe row. Missing when its heading already says it all. */
    private final Map<RecipeRow, String> recipeNotes = new HashMap<>();
    private List<Clash> clashes;
    private Integer editingSlot;
    private RecipeFluids.Stack editingFluid;
    private String fluidTarget;
    private String fluidAmount;
    private String pickerQuery = "";
    private ConflictRow selectedConflict;
    private String selectedWood;
    private String projectName = "";
    private ActionType pending;
    private boolean dirty;
    private static final int MAX_STEPS = 500;
    private final Deque<StagedChanges.Snapshot> edits = new ArrayDeque<>();
    private final Deque<StagedChanges.Snapshot> undone = new ArrayDeque<>();
    /** What is staged when nothing is unsaved, or null when even the loaded state is unsaved. */
    private StagedChanges.Snapshot clean;
    private boolean hasDraft;
    /** Edits that saving only the companion config leaves unsaved. */
    private boolean planDirty;
    private boolean closeWarned;
    private boolean resetArmed;
    private boolean restartRequired;
    private String message = "";
    private int messageColor = GRAY;
    private int stagedTotal;

    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;
    private int left;
    private int top;
    private int contentWidth;
    private int bottom;
    private int sideX;
    private int sideWidth;
    private int bottomTextWidth;
    private final Map<ActionType, Widget> serverButtons = new EnumMap<>(ActionType.class);
    private final Map<Tab, Widget> tabButtons = new EnumMap<>(Tab.class);
    private Widget selectAll;
    private Widget formatButton;
    private boolean confirmApply;
    private Widget decrement;
    private Widget increment;
    private Widget resetSlot;
    private Widget stageFluid;
    private Widget disableRecipe;
    private Widget revertRecipe;
    private Widget dropModClashes;
    private Set<String> dropRecipes = Set.of();

    private record Widget(String id, int x, int y, int width) {
        boolean hovered(int mouseX, int mouseY) {
            return inside(mouseX, mouseY, x, y, width, 18);
        }
    }

    private String hoverItem;
    private List<String> hoverText = List.of();
    /** What Ctrl+C copies: the recipe, item or tag under the mouse. */
    private String hoverId;
    private int searchWidth;

    public MatchPatchController(UiHost host, OpenUiPayload payload) {
        this(host, payload, new View());
    }

    public MatchPatchController(UiHost host, OpenUiPayload payload, View view) {
        this.host = host;
        this.view = view;
        tab = view.tab;
        use(payload);
        staged.load(payload);
        clean = staged.snapshot();
        if (staged.draftOutdated()) say(DRAFT_OUTDATED, GOLD);
    }

    private void use(OpenUiPayload next) {
        payload = next;
        hasDraft = next.draft() != null;
        diagnostics = null;
        inspected = null;
        loadEntries();
        grids.clear();
        next.recipeGrids().forEach(grid -> grids.put(grid.recipeId(), grid));
        selectedRecipe = null;
        editingSlot = null;
        editingFluid = null;
        pickerCatalog = null;
        displayNames.clear();
        clashes = null;
        selectedConflict = null;
    }

    public void onActionResponse(ActionResponse response) {
        ActionType action = pending;
        pending = null;
        closeWarned = false;
        confirmApply = action == ActionType.APPLY && response.confirmApply();
        if (response.ok() && (action == ActionType.UNDO_COMPANION_CONFIG || action == ActionType.RESET)) {
            // The server compares the companion configs with the ones this game loaded.
            restartRequired = response.restartRequired();
        } else {
            restartRequired |= response.restartRequired();
        }
        say(response.message(), confirmApply ? GOLD : response.ok() ? GREEN : RED);
        if (response.refreshedPayload() != null) {
            var before = staged.snapshot();
            use(response.refreshedPayload());
            if (action == ActionType.SAVE_COMPANION_CONFIG || action == ActionType.UNDO_COMPANION_CONFIG) {
                boolean saved = response.ok() && action == ActionType.SAVE_COMPANION_CONFIG;
                staged.companionsAnswered(payload, saved);
                if (staged.everyCompatCount() + staged.almostUnifiedCount() == 0) {
                    dirty = planDirty;
                    if (clean != null) clean = clean.with(staged.snapshot().companions());
                }
            } else {
                staged.load(payload);
                // Undo and reset load what the server has, so nothing is unsaved even when a part of them failed.
                dirty = !response.ok() && action != ActionType.UNDO && action != ActionType.RESET;
                // When only the companion write failed, the staged plan is already the active one.
                planDirty = dirty && !staged.matchesActivePatch();
                clean = dirty ? null : staged.snapshot();
                // A successful Apply loads what was staged, so it is no step of its own.
                boolean applied = response.ok() && (action == ActionType.APPLY || action == ActionType.CONFIRM_APPLY);
                if (!applied) remember(before);
                if (staged.draftOutdated()) say((message + " " + DRAFT_OUTDATED).strip(), response.ok() ? GOLD : RED);
            }
        } else if (response.ok() && action == ActionType.SAVE_DRAFT) {
            dirty = false;
            planDirty = false;
            clean = staged.snapshot();
            hasDraft = true;
        }
        if (response.revision() != null) staged.revision(response.revision());
        rebuildWidgets();
    }

    private static final String DRAFT_OUTDATED = "This draft was saved for a different patch. Check Review before applying.";

    private void say(String text, int color) {
        message = text == null ? "" : text;
        messageColor = color;
        // Any newer message replaces the reset warning, so the next click must warn again.
        resetArmed = false;
        if (serverButtons.containsKey(ActionType.RESET)) label(serverButtons.get(ActionType.RESET), "Reset All");
    }

    private void send(ActionType type) {
        if (pending != null) {
            return;
        }
        if (type == ActionType.APPLY && confirmApply) {
            type = ActionType.CONFIRM_APPLY;
        }
        confirmApply = false;
        closeWarned = false;
        try {
            pending = type;
            say(switch (type) {
                case APPLY -> "Checking the patch...";
                case CONFIRM_APPLY, UNDO, RESET -> "Reloading Minecraft data...";
                default -> "Waiting for the server...";
            }, GRAY);
            host.sendAction(staged.request(type, projectName));
        } catch (IllegalArgumentException e) {
            pending = null;
            say(e.getMessage(), RED);
        }
        updateButtons();
    }

    /** Edits wait for the server's answer because it can replace everything that is staged. */
    private void edit(Runnable change) {
        if (pending != null) {
            return;
        }
        say("", GRAY);
        confirmApply = false;
        var plan = staged.plan();
        String format = staged.format();
        var before = staged.snapshot();
        change.run();
        remember(before);
        dirty = true;
        planDirty |= !plan.equals(staged.plan()) || !format.equals(staged.format());
        closeWarned = false;
        if (resetArmed) say("", GRAY);
        changed();
        updateButtons();
        host.playClickSound();
    }

    /** Adds an undo step unless nothing changed. */
    private void remember(StagedChanges.Snapshot before) {
        if (before.equals(staged.snapshot())) return;
        undone.clear();
        push(edits, before);
    }

    private static void push(Deque<StagedChanges.Snapshot> steps, StagedChanges.Snapshot step) {
        steps.push(steps.isEmpty() ? step : step.sharing(steps.peek()));
        if (steps.size() > MAX_STEPS) steps.removeLast();
    }

    /** Ctrl+Z and Ctrl+Y only change what is staged, so they also work across Apply, Clear Draft and Reset. */
    private void step(Deque<StagedChanges.Snapshot> from, Deque<StagedChanges.Snapshot> to, String empty) {
        if (pending != null) return;
        var before = staged.snapshot();
        // A step can match the current state after companion settings were saved.
        while (!from.isEmpty() && staged.snapshot().equals(before)) staged.restore(from.pop());
        var now = staged.snapshot();
        if (now.equals(before)) {
            say(empty, GRAY);
            return;
        }
        push(to, before);
        dirty = clean == null || !clean.equals(now);
        planDirty = clean == null || !clean.samePlan(now);
        confirmApply = false;
        closeWarned = false;
        say("", GRAY);
        changed();
        updateButtons();
        host.playClickSound();
    }

    private void changed() {
        stagedTotal = staged.total();
        var members = new HashMap<String, List<String>>();
        staged.plan().tagAdditions().forEach(addition -> members.put(addition.tag(), addition.items()));
        stagedMembers = members;
        tagIcons.clear();
        recipeHints.clear();
        stagedList.rows(staged.entries());
        if (tab == Tab.DRAFT && reviewing) {
            review = staged.review(grids);
            reviewList.rows(reviewRows(review.changes()));
        }
    }

    /** Whether replacing this screen would lose something. */
    public boolean hasUnsavedEdits() {
        return dirty || pending != null;
    }

    public boolean isBusy() {
        return pending != null;
    }

    /** For the headless self-test. */
    public int stagedCount() {
        return stagedTotal;
    }

    /** The recipe shown in the editor, or null. */
    public String selectedRecipeId() {
        return selectedRecipe == null ? null : selectedRecipe.id();
    }

    /** For the headless self-test. */
    public String statusMessage() {
        return message;
    }

    public void init(int screenWidth, int screenHeight) {
        width = screenWidth;
        height = screenHeight;
        rebuildWidgets();
    }

    private void rebuildWidgets() {
        host.clearWidgets();
        view.tab = tab;
        panelWidth = Math.min(width - 8, 760);
        panelHeight = Math.min(height - 8, 460);
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;
        left = panelX + 6;
        top = panelY + 26;
        contentWidth = panelWidth - 12;
        bottom = panelY + panelHeight - 26;
        sideWidth = tab == Tab.WOOD ? contentWidth * 46 / 100
                : Math.max(RECIPE_WIDTH + 4, Math.min(contentWidth * 2 / 5, tab == Tab.DRAFT ? 230 : 190));
        sideX = left + contentWidth - sideWidth;
        serverButtons.clear();
        tabButtons.clear();
        selectAll = null;
        inspectAction = null;
        formatButton = null;
        decrement = null;
        increment = null;
        resetSlot = null;
        stageFluid = null;
        disableRecipe = null;
        revertRecipe = null;
        dropModClashes = null;
        if (resetArmed) say("", GRAY);

        int tabWidth = contentWidth / Tab.values().length;
        for (Tab value : Tab.values()) {
            tabButtons.put(value, button("tab." + value.name().toLowerCase(Locale.ROOT), "", left + value.ordinal() * tabWidth, panelY + 5, tabWidth - 2, () -> {
                if (tab == value) return;
                editingSlot = null;
                editingFluid = null;
                tab = value;
                rebuildWidgets();
            }));
        }
        if (tab == Tab.DRAFT) {
            initDraft();
        } else if (!pickerOpen()) {
            initSearch();
        }
        if (tab == Tab.DIAGNOSE) {
            if (diagnostics == null) diagnostics = new DiagnosticIndex(payload, host);
            button("diagnose.kind", diagnosticKind == null ? "All" : titleCase(diagnosticKind.name().toLowerCase(Locale.ROOT)),
                    left + mainWidth() - 64, top - 1, 64, () -> {
                var kinds = DiagnosticIndex.Kind.values();
                int index = diagnosticKind == null ? 0 : diagnosticKind.ordinal() + 1;
                diagnosticKind = index == kinds.length ? null : kinds[index];
                diagnosticsList.scrollTo(0);
                rebuildWidgets();
            });
            inspectAction = button("diagnose.action", "", sideX, top - 1, sideWidth, this::diagnosticAction);
        }
        if (tab == Tab.RECIPES) initRecipeControls();
        layoutLists();

        int y = panelY + panelHeight - 22;
        int x = left + contentWidth;
        x -= 42;
        button("close", "Close", x, y, 42, this::onClose);
        x -= 44;
        serverButton(ActionType.UNDO, "Undo", x, y, 42);
        x -= 82;
        serverButton(ActionType.APPLY, "Apply", x, y, 80);
        x -= 44;
        serverButton(ActionType.SAVE_DRAFT, "Save", x, y, 42);
        bottomTextWidth = x - left - 6;
        changed();
        filter();
        if (tab == Tab.CONFLICTS) initConflictControls();
        updateButtons();
    }

    private Widget button(String id, String label, int x, int y, int width, Runnable action) {
        host.addButton(id, x, y, width, 18, fit(label, width - LABEL_PADDING), true, action);
        return new Widget(id, x, y, width);
    }

    private Widget serverButton(ActionType type, String label, int x, int y, int width) {
        Widget button = button("action." + type.name().toLowerCase(Locale.ROOT), label, x, y, width, () -> send(type));
        serverButtons.put(type, button);
        return button;
    }

    private void label(Widget button, String text) {
        host.setButtonLabel(button.id(), fit(text, button.width() - LABEL_PADDING));
    }

    private void active(Widget button, boolean enabled) {
        host.setButtonActive(button.id(), enabled);
    }

    private void initSearch() {
        searchWidth = tab == Tab.DIAGNOSE ? mainWidth() - 68 : tab == Tab.WOOD ? mainWidth()
                : Math.min(220, contentWidth - (sortable() ? 162 : 90));
        String hint = tab == Tab.RECIPES ? "Find recipes, items or fluids" : "Search...";
        host.addTextBox("search", left + 1, top + 1, searchWidth - 2, 14, fit(hint, searchWidth - 10),
                searches.getOrDefault(tab, ""), text -> {
                    if (!text.equals(searches.put(tab, text))) {
                        // The list jumps to the first match. Keep the preview on that same row.
                        if (tab == Tab.RECIPES) selectedRecipe = null;
                        if (tab == Tab.DIAGNOSE) inspected = null;
                    }
                    activeLists().get(0).scrollTo(0);
                    filter();
                    updateButtons();
                });
        if (sortable()) {
            button("sort", view.sort.label, left + searchWidth + 4, top - 1, 68, () -> {
                view.sort = view.sort.next();
                activeLists().get(0).scrollTo(0);
                rebuildWidgets();
                if (tab == Tab.ITEMS) itemList.reveal(selectedItem);
                else recipeList.reveal(selectedRecipe);
            });
            selectAll = button("selectShown", "", left + searchWidth + 76, top - 1, 84, this::toggleAll);
        } else if (tab == Tab.WOOD && (payload.everyCompat().installed() || payload.almostUnified().installed())) {
            serverButton(ActionType.SAVE_COMPANION_CONFIG, "Save config", left + contentWidth - 74, top - 1, 74);
        }
    }

    private boolean sortable() {
        return tab == Tab.ITEMS || tab == Tab.RECIPES;
    }

    /** Sorts by what the row is called or by its mod. Without a sort order the rows stay as the scan found them. */
    private <T> void sort(List<T> rows, Function<T, String> name, Function<T, String> id) {
        Comparator<T> byName = Comparator.comparing(name, String.CASE_INSENSITIVE_ORDER);
        if (view.sort == Sort.NAME) rows.sort(byName);
        if (view.sort == Sort.MOD) rows.sort(Comparator.<T, String>comparing(row -> namespace(id.apply(row))).thenComparing(byName));
    }

    private void initDraft() {
        int y = top;
        int half = sideWidth / 2;
        button("draft.review", reviewing ? "Edit" : "Review", left, top, 52, () -> {
            reviewing = !reviewing;
            reviewList.scrollTo(0);
            rebuildWidgets();
        });
        formatButton = button("format", "", sideX, y, sideWidth, () -> edit(staged::toggleFormat));
        y += 31;
        host.addTextBox("project", sideX + 1, y + 1, sideWidth - 2, 14, "Project name", projectName, text -> {
            String valid = text.replaceAll("[^a-zA-Z0-9_-]", "");
            projectName = valid.substring(0, Math.min(64, valid.length()));
            if (!projectName.equals(text)) host.setTextBoxValue("project", projectName);
            updateButtons();
        });
        y += 18;
        serverButton(ActionType.EXPORT_PROJECT, "Export", sideX, y, half - 1);
        serverButton(ActionType.IMPORT_PROJECT, "Import", sideX + half + 1, y, sideWidth - half - 1);
        y += 20;
        serverButton(ActionType.CLEAR_DRAFT, "Clear Draft", sideX, y, half - 1);
        serverButtons.put(ActionType.RESET, button("action.reset", "Reset All", sideX + half + 1, y,
                sideWidth - half - 1, () -> {
                    if (resetArmed) {
                        resetArmed = false;
                        send(ActionType.RESET);
                    } else {
                        say("Erases all fixes and undo history.", GOLD);
                        resetArmed = true;
                        label(serverButtons.get(ActionType.RESET), "Confirm?");
                    }
                }));
        if (payload.canUndoCompanionConfig()) {
            serverButton(ActionType.UNDO_COMPANION_CONFIG, "Undo config changes", sideX, y + 20, sideWidth);
        }
    }

    private int mainWidth() {
        return contentWidth - sideWidth - 4;
    }

    private void layoutLists() {
        int listTop = top + 19;
        int listHeight = bottom - listTop;
        int mainWidth = mainWidth();
        diagnosticsList.bounds(left, listTop, mainWidth, listHeight);
        evidenceList.bounds(sideX, listTop, sideWidth, listHeight);
        itemList.bounds(left, listTop, contentWidth, listHeight);
        recipeList.bounds(left, listTop, mainWidth, listHeight);
        int pickerOffset = editingFluid == null ? 59 : 79;
        pickerList.bounds(sideX, listTop + pickerOffset, sideWidth, listHeight - pickerOffset);
        conflictList.bounds(left, listTop, mainWidth, listHeight);
        groupList.bounds(sideX, listTop + 34, sideWidth, listHeight - 34);
        woodList.bounds(left, listTop, mainWidth, listHeight);
        // Always leave room for the disable note so that rows do not move under the mouse.
        int noteHeight = wrap(EC_DISABLE_WARNING, sideWidth).size() * LINE + 2;
        entryList.bounds(sideX, listTop + noteHeight, sideWidth, listHeight - noteHeight);
        stagedList.bounds(left, top + 21, mainWidth, bottom - top - 21);
        reviewList.bounds(left, top + 21, mainWidth, bottom - top - 21);
    }

    private List<ScrollList<?>> activeLists() {
        return switch (tab) {
            case DIAGNOSE -> List.of(diagnosticsList, evidenceList);
            case ITEMS -> List.of(itemList);
            case RECIPES -> pickerOpen() ? List.of(recipeList, pickerList) : List.of(recipeList, fluidList);
            case CONFLICTS -> shownConflict() instanceof GroupRow ? List.of(conflictList, groupList) : List.of(conflictList);
            case WOOD -> List.of(woodList, entryList);
            case DRAFT -> reviewing ? List.of(reviewList) : List.of(stagedList);
        };
    }

    private boolean matches(String... values) {
        String query = searches.getOrDefault(tab, "").strip().toLowerCase(Locale.ROOT);
        return query.isEmpty() || Arrays.stream(values)
                .anyMatch(value -> value != null && value.toLowerCase(Locale.ROOT).contains(query));
    }

    private void filter() {
        AuditReport report = payload.report();
        switch (tab) {
            case ITEMS -> {
                var rows = new ArrayList<TagRow>();
                for (var finding : report.untaggedLookalikes()) {
                    rows.add(new TagRow(finding.itemId(), itemName(finding.itemId()),
                            finding.confidence(), finding.reason(),
                            StagedChanges.plainTag(finding.suggestedTag()), List.of(finding.itemId())));
                }
                for (var finding : report.brokenTags()) {
                    String bridge = finding.suggestedBridgeTag();
                    rows.add(new TagRow(bridge, "#" + StagedChanges.plainTag(finding.tag()), null,
                            finding.reason() + " " + usedBy(finding.recipeCount()) + ".",
                            StagedChanges.plainTag(finding.tag()), bridge == null ? List.of() : List.of(bridge)));
                }
                rows.removeIf(row -> !matches(row.title(), row.icon(), row.tag()));
                sort(rows, TagRow::title, row -> row.values().isEmpty() || row.confidence() == null ? row.tag() : row.icon());
                itemList.rows(rows);
            }
            case RECIPES -> {
                var rows = new ArrayList<RecipeRow>();
                var shownFindings = new HashSet<String>();
                for (var finding : report.hardcodedRecipes()) {
                    if (matches(finding.recipeId(), finding.hardcodedItem(), finding.suggestedTag(),
                            itemName(finding.resultItem()), itemName(finding.hardcodedItem()))
                            || matchesMachine(grids.get(finding.recipeId()))) {
                        shownFindings.add(finding.recipeId());
                        rows.add(new RecipeRow(finding.recipeId(), finding.resultItem(), finding));
                    }
                }
                // A match on a different input is useful for manual editing, but should not select an unrelated fix.
                grids.values().stream().filter(grid -> !shownFindings.contains(grid.recipeId()))
                        .filter(grid -> matches(grid.recipeId(), grid.outputItemId(), itemName(grid.outputItemId()))
                                || matchesMachine(grid)
                                || grid.slots3x3().stream().flatMap(List::stream).anyMatch(input ->
                                    matches(input) || !input.startsWith("#") && matches(itemName(input))))
                        .forEach(grid -> rows.add(new RecipeRow(grid.recipeId(), grid.outputItemId(), null)));
                sort(rows, this::recipeTitle, RecipeRow::id);
                // Typing a recipe or item id should put that exact recipe first, ahead of recipes that merely use it.
                String query = searches.getOrDefault(tab, "").strip().toLowerCase(Locale.ROOT);
                if (!query.isEmpty()) {
                    rows.sort(Comparator.comparingInt(row -> searchRank(row, query)));
                }
                List<RecipeListRow> shown;
                if (view.sort == Sort.FOUND) {
                    shown = groupRecipes(rows, query);
                } else {
                    grouped.clear();
                    shown = new ArrayList<>(rows);
                }
                recipeList.rows(shown);
                noteRecipes(shown);
                if (!shown.contains(selectedRecipe)) {
                    selectedRecipe = recipeRows().findFirst().orElse(null);
                }
            }
            case CONFLICTS -> {
                var rows = new ArrayList<ConflictRow>();
                if (clashes == null) clashes = clashes(report.recipeCollisions());
                for (var clash : clashes) {
                    if (matches(clash.input()) || clash.findings().stream().anyMatch(f -> matches(f.conflictingInput(), f.recipeType()))
                            || clash.recipes().stream().anyMatch(r -> matches(r.recipe(), r.result(), stackNames(r.result())))) {
                        rows.add(new ConflictHeader(clash));
                        clash.recipes().forEach(recipe -> rows.add(new CollisionRow(clash, recipe)));
                    }
                }
                for (var group : report.duplicateGroups()) {
                    if (matches(group.normalizedName(), group.suggestedTag())
                            || group.items().stream().anyMatch(item -> matches(item.id(), item.displayName()))) {
                        rows.add(new GroupRow(group));
                    }
                }
                conflictList.rows(rows);
                // A search keeps the selection: its button needs a rebuild, which would take the focus from the search box.
                if (selectedConflict == null) {
                    select(rows.stream().filter(row -> !(row instanceof ConflictHeader)).findFirst().orElse(null));
                }
            }
            case WOOD -> {
                woodList.rows(report.woodMatrix().woodSets().stream()
                        .filter(wood -> !namespace(wood.woodId()).equals("minecraft"))
                        .filter(wood -> matches(wood.name(), wood.woodId()))
                        .sorted(Comparator.comparing(WoodMatrix.WoodSet::name, String.CASE_INSENSITIVE_ORDER)).toList());
            }
            case DIAGNOSE -> {
                var rows = diagnostics.search(searches.getOrDefault(tab, ""), diagnosticKind);
                diagnosticsList.rows(rows);
                inspect(rows.contains(inspected) ? inspected : rows.isEmpty() ? null : rows.get(0));
            }
            case DRAFT -> { }
        }
    }

    /** Puts recipes for one input under one heading when each of them clashes with all the others or makes the same result. */
    private List<Clash> clashes(List<RecipeCollisionFinding> findings) {
        var recipes = new HashMap<String, Clashing>();
        var pairs = new LinkedHashMap<String, Map<String, RecipeCollisionFinding>>();
        for (var finding : findings) {
            recipes.put(finding.recipeA(), new Clashing(finding.recipeA(), finding.resultA(), finding.modA()));
            recipes.put(finding.recipeB(), new Clashing(finding.recipeB(), finding.resultB(), finding.modB()));
            pairs.computeIfAbsent(finding.recipeA(), key -> new LinkedHashMap<>()).put(finding.recipeB(), finding);
            pairs.computeIfAbsent(finding.recipeB(), key -> new LinkedHashMap<>()).put(finding.recipeA(), finding);
        }
        var shown = new HashSet<RecipeCollisionFinding>();
        var result = new ArrayList<Clash>();
        for (var finding : findings) {
            if (shown.contains(finding)) continue;
            var members = new ArrayList<>(List.of(finding.recipeA(), finding.recipeB()));
            var covered = new ArrayList<>(List.of(finding));
            var candidates = new LinkedHashSet<>(pairs.get(finding.recipeA()).keySet());
            candidates.addAll(pairs.get(finding.recipeB()).keySet());
            for (String other : candidates) {
                if (members.contains(other)) continue;
                var links = pairs.get(other);
                boolean fits = members.stream().allMatch(member -> {
                    var link = links.get(member);
                    if (link == null) return recipes.get(other).result().equals(recipes.get(member).result());
                    return link.conflictingInput().equals(finding.conflictingInput());
                });
                if (!fits) continue;
                members.stream().map(links::get).filter(Objects::nonNull).forEach(covered::add);
                members.add(other);
            }
            shown.addAll(covered);
            String input = RecipeFluids.create(finding.recipeType()) ? stackNames(finding.conflictingInput())
                    : ingredients(finding.conflictingInput());
            result.add(new Clash(input, members.stream().map(recipes::get).toList(), List.copyOf(covered)));
        }
        return result;
    }

    /** Keep fluid amounts and units. Only item IDs should be looked up in the item registry. */
    private String stackNames(String value) {
        if (value == null || !value.contains(" ")) return itemName(value);
        return ITEM_ID.matcher(value).replaceAll(match -> {
            String before = value.substring(0, match.start());
            String name = before.endsWith("mB ") || before.endsWith("droplets ")
                    ? fluidName(match.group()) : itemName(match.group());
            return java.util.regex.Matcher.quoteReplacement(name);
        });
    }

    /** The preview shows where each ingredient goes, so a heading only counts them. */
    private String ingredients(String input) {
        var counts = new LinkedHashMap<String, Integer>();
        ITEM_ID.matcher(input).results().forEach(id -> counts.merge(id.group(), 1, Integer::sum));
        return counts.entrySet().stream().map(e -> (e.getValue() > 1 ? e.getValue() + "x " : "") + itemName(e.getKey()))
                .collect(Collectors.joining(" + "));
    }

    /** Disabling the last recipe for an input would make it useless, so another one comes back. */
    private void disable(Set<String> recipes) {
        recipes.forEach(recipe -> staged.setRemoved(recipe, true));
        for (var clash : clashes) {
            var ids = clash.recipes().stream().map(Clashing::recipe).toList();
            if (ids.stream().noneMatch(recipes::contains) || !ids.stream().allMatch(staged::isRemoved)) continue;
            ids.stream().filter(id -> !recipes.contains(id)).findFirst().ifPresent(id -> staged.setRemoved(id, false));
        }
    }

    private void inspect(DiagnosticIndex.Row row) {
        inspected = row;
        var lines = row == null ? List.<String>of() : diagnostics.details(row);
        evidenceList.rows(lines.stream().flatMap(line -> wrap(line, evidenceList.rowWidth() - 8).stream()).toList());
        evidenceList.scrollTo(0);
    }

    private boolean canOpenRecipe() {
        return inspected != null && (inspected.kind() == DiagnosticIndex.Kind.RECIPE
                || inspected.kind() == DiagnosticIndex.Kind.PACK) && grids.containsKey(inspected.id());
    }

    private void diagnosticAction() {
        if (pending != null) return;
        var bridge = diagnostics.bridge(inspected);
        if (bridge != null) {
            var values = List.of(bridge.suggestedBridgeTag());
            edit(() -> staged.setTag(bridge.tag(), values, !staged.hasTag(bridge.tag(), values)));
        } else if (canOpenRecipe() || diagnostics.hasFluidRecipes(inspected)) {
            searches.put(Tab.RECIPES, inspected.id());
            tab = Tab.RECIPES;
            selectedRecipe = null;
            recipeList.scrollTo(0);
            rebuildWidgets();
        }
    }

    private void renderDiagnostics(int mouseX, int mouseY) {
        diagnosticsList.render(host, mouseX, mouseY, (row, x, y, w, hovered) -> {
            if (row.equals(inspected)) host.fill(x, y, x + w, y + ROW, 0x503B8391);
            text(row.id(), x + 4, y + 2, w - 8, WHITE);
            String hint = diagnosticKind == null && !row.hint().equals("Item tag") ? titleCase(row.kind().name().toLowerCase(Locale.ROOT)) + ": " + row.hint()
                    : row.hint();
            text(hint, x + 4, y + 12, w - 8, AQUA);
            if (hovered) hoverId = row.id();
            if (hovered && (cut(row.id(), w - 8) || cut(hint, w - 8))) hoverText = tooltipLines(row.id(), row.hint());
        });
        empty(diagnosticsList, diagnosticKind == DiagnosticIndex.Kind.LOG ? "No recognized clues." : "No entries.");
        evidenceList.render(host, mouseX, mouseY, (line, x, y, w, hovered) ->
                text(line, x + 4, y + 2, w - 8, line.startsWith("No registered") ? AMBER : WHITE));
    }

    private void select(ConflictRow row) {
        selectedConflict = row;
        if (row instanceof GroupRow group) {
            groupList.rows(group.group().items());
            groupList.scrollTo(0);
        }
    }

    private void loadEntries() {
        var rows = new ArrayList<EntryRow>();
        if (payload.everyCompat().installed()) {
            payload.everyCompat().entries().entrySet().stream()
                    .filter(entry -> !entry.getValue().isEmpty())
                    .map(entry -> new EntryRow(entry.getKey(), null, modName(entry.getKey())))
                    .sorted(Comparator.comparing(EntryRow::label, String.CASE_INSENSITIVE_ORDER))
                    .forEach(header -> {
                        rows.add(header);
                        payload.everyCompat().entries().get(header.mod()).keySet().stream().sorted()
                                .forEach(name -> rows.add(new EntryRow(header.mod(), name, titleCase(name))));
                    });
        }
        entryList.rows(rows);
    }

    private String modName(String module) {
        String name = host.modDisplayName(module);
        if (name == null) name = host.modDisplayName(WoodOrigins.decorMod(module));
        return name == null ? titleCase(WoodOrigins.decorMod(module)) : name;
    }

    private static String titleCase(String id) {
        return Arrays.stream(id.split("[_/ ]+")).filter(word -> !word.isEmpty())
                .map(word -> Character.toUpperCase(word.charAt(0)) + word.substring(1)).collect(Collectors.joining(" "));
    }

    private String itemName(String id) {
        if (id == null) return "";
        return displayNames.computeIfAbsent(id, key -> {
            String name = host.itemDisplayName(key);
            return name == null || name.isBlank() ? titleCase(WoodOrigins.path(key)) : name;
        });
    }

    private static final Pattern SHARED_NAMESPACE = Pattern.compile("^#(?:c|forge|minecraft):");
    private static final Pattern ID = Pattern.compile("#?[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Pattern SLOT_CHANGE = Pattern.compile("(.+) / (Slots? [0-9, ]+|Input .+)");
    private static final int DETAIL_LINES = 18;
    /** Only the x at the start of a staged row removes it. */
    private static final int REMOVE_AREA = 14;

    /** Leaves out the namespaces that nearly every tag has. Tooltips and Ctrl+C keep the full ID. */
    private static String shortTag(String tag) {
        return SHARED_NAMESPACE.matcher(tag).replaceFirst("#");
    }

    private String recipeName(String id) {
        var grid = grids.get(id);
        if (grid != null && grid.primaryFluid() != null) return fluidName(grid.primaryFluid().selector());
        String result = grid == null ? null : itemIcon(grid.outputItemId());
        return result == null ? titleCase(WoodOrigins.path(id)) : itemName(result);
    }

    private String recipeTitle(RecipeRow row) {
        var grid = grids.get(row.id());
        if (grid != null && grid.primaryFluid() != null) return fluidName(shownFluid(grid, grid.primaryFluid()));
        return grids.containsKey(row.id()) ? recipeName(row.id()) : itemName(row.result());
    }

    private static String fluidName(String selector) {
        return selector.startsWith("#") ? shortTag(selector) : titleCase(WoodOrigins.path(selector));
    }

    private String shownFluid(RecipeGridInfo grid, RecipeFluids.Stack fluid) {
        var change = staged.fluidEdit(grid.recipeId(), fluid);
        return change == null ? fluid.selector() : change.to();
    }

    private String fluidTagSummary(String selector, boolean full) {
        if (!selector.startsWith("#")) return null;
        var members = payload.diagnostics().fluids().members(selector);
        if (members.isEmpty()) return null;
        String count = members.size() + (members.size() == 1 ? " fluid" : " fluids");
        return count + " · " + (full ? some(members, 12) : some(members.stream().map(MatchPatchController::fluidName).toList(), 3));
    }

    private static String shortFluidValue(String value, String unit) {
        return ID.matcher(value.replace(" " + unit + " · ", " ")).replaceAll(match -> fluidName(match.group()));
    }

    private boolean matchesMachine(RecipeGridInfo grid) {
        if (grid == null) return false;
        if (matches(grid.recipeType())) return true;
        if (grid.fluids().isEmpty()) return false;
        String query = searches.getOrDefault(tab, "").strip().toLowerCase(Locale.ROOT);
        if (query.equals("fluid") || query.equals("fluids")) return true;
        for (var fluid : grid.fluids()) {
            if (matches(fluid.selector(), fluidName(fluid.selector()))) return true;
            if (fluid.selector().startsWith("#") && payload.diagnostics().fluids().tags()
                    .getOrDefault(fluid.selector().substring(1), List.of()).contains(query)) return true;
        }
        return false;
    }

    /** Shows names instead of IDs. A recipe can have the ID of an item, so the caller says which one comes first. */
    private String readable(String text, String recipe) {
        String start = "";
        if (recipe != null && text.startsWith(recipe)) {
            start = recipeName(recipe);
            text = text.substring(recipe.length());
        }
        return start + ID.matcher(text).replaceAll(match -> java.util.regex.Matcher.quoteReplacement(
                match.group().startsWith("#") ? shortTag(match.group()) : itemName(match.group())));
    }

    /** Recipes that change the same way share one row. */
    private List<ReviewRow> reviewRows(List<StagedChanges.Change> changes) {
        var groups = new LinkedHashMap<List<String>, List<String>>();
        var labels = new HashMap<List<String>, List<String>>();
        var rows = new ArrayList<ReviewRow>();
        for (var change : changes) {
            var slot = SLOT_CHANGE.matcher(change.label());
            boolean state = grids.containsKey(change.label());
            if (!state && !slot.matches()) continue;
            var key = List.of(change.before(), change.after());
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(state ? change.label() : slot.group(1));
            labels.computeIfAbsent(key, k -> new ArrayList<>()).add(change.label());
        }
        var done = new HashSet<List<String>>();
        for (var change : changes) {
            boolean state = grids.containsKey(change.label());
            if (state || SLOT_CHANGE.matcher(change.label()).matches()) {
                var key = List.of(change.before(), change.after());
                if (!done.add(key)) continue;
                var recipes = new LinkedHashSet<>(groups.get(key));
                String names = recipes.stream().map(this::recipeName).distinct().collect(Collectors.joining(", "));
                var details = new ArrayList<String>();
                if (!state) details.add(change.before() + " -> " + change.after());
                if (recipes.size() == 1) details.addAll(labels.get(key));
                else details.addAll(byMod(recipes));
                rows.add(new ReviewRow(state ? null : change.before().split(" or ")[0],
                        state ? change.after() : readable(change.before(), null) + " -> " + readable(change.after(), null),
                        recipes.size() == 1 ? names : recipes.size() + " recipes: " + names, "", List.copyOf(details)));
                continue;
            }
            int split = change.label().indexOf(" / ");
            String first = split < 0 ? change.label() : change.label().substring(0, split);
            boolean toggle = first.startsWith("Wood ") || first.startsWith("Blocks ");
            String title = toggle ? change.label() : readable(change.label(), first.startsWith("#") ? null : first);
            var details = new ArrayList<String>();
            if (!title.equals(change.label())) details.add(change.label());
            details.addAll(change.details());
            if (change.label().contains(" / Fluid ")) {
                String unit = RecipeFluids.editUnit(payload.report().loader());
                rows.add(new ReviewRow(null, title + " · " + unit, shortFluidValue(change.before(), unit) + " -> ",
                        shortFluidValue(change.after(), unit), List.copyOf(details)));
                continue;
            }
            rows.add(new ReviewRow(first.startsWith("#") && split > 0 ? change.label().substring(split + 3) : null, title,
                    change.before().equals(StagedChanges.NO_PATCH) ? "" : change.before() + " -> ", change.after(), List.copyOf(details)));
        }
        return rows;
    }

    /** One line per mod, so a long list of recipes does not repeat the mod's ID. */
    private static List<String> byMod(Collection<String> recipes) {
        var mods = new LinkedHashMap<String, List<String>>();
        recipes.forEach(id -> mods.computeIfAbsent(id.substring(0, id.indexOf(':') + 1), k -> new ArrayList<>())
                .add(id.substring(id.indexOf(':') + 1)));
        return mods.entrySet().stream().map(mod -> mod.getKey() + " " + some(mod.getValue(), 16)).toList();
    }

    /** Names the mod once per heading. Only recipes that look the same get their ID. */
    private void noteRecipes(List<RecipeListRow> rows) {
        recipeNotes.clear();
        var sameName = new HashMap<String, Set<String>>();
        for (var row : rows) {
            if (row instanceof RecipeRow recipe) {
                sameName.computeIfAbsent(recipeTitle(recipe), key -> new HashSet<>()).add(recipe.id());
            }
        }
        var single = rows.stream().filter(RecipeHeader.class::isInstance).map(RecipeHeader.class::cast)
                .filter(header -> headerMod(header) != null).flatMap(header -> header.findings().stream()).collect(Collectors.toSet());
        for (var row : rows) {
            if (!(row instanceof RecipeRow recipe)) continue;
            var ids = sameName.get(recipeTitle(recipe));
            if (ids.size() > 1) {
                String path = WoodOrigins.path(recipe.id());
                boolean unique = ids.stream().filter(id -> WoodOrigins.path(id).equals(path)).count() == 1;
                recipeNotes.put(recipe, unique ? path : recipe.id());
            } else if (!single.contains(recipe.finding())) {
                recipeNotes.put(recipe, modName(namespace(recipe.id())));
            }
        }
    }

    /** The mod that every recipe under the heading comes from, or null when there are more. */
    private static String headerMod(RecipeHeader header) {
        var mods = header.findings().stream().map(finding -> namespace(finding.recipeId())).distinct().toList();
        return mods.size() == 1 ? mods.get(0) : null;
    }

    private int searchRank(RecipeRow row, String query) {
        if (row.id().equals(query)) return 0;
        if (query.equals(row.result())) return 1;
        var grid = grids.get(row.id());
        if (grid != null) {
            for (var fluid : grid.fluids()) {
                if (fluid.output() && query.equals(fluid.selector())) return 1;
            }
        }
        return 2;
    }

    /** Exact search matches stay on top. Recipes with the same replacement follow under one heading, then the rest. */
    private List<RecipeListRow> groupRecipes(List<RecipeRow> rows, String query) {
        var top = new ArrayList<RecipeListRow>();
        var rest = new ArrayList<RecipeListRow>();
        var groups = new LinkedHashMap<String, List<RecipeRow>>();
        for (var row : rows) {
            if (!query.isEmpty() && searchRank(row, query) < 2) {
                top.add(row);
            } else if (row.finding() == null) {
                rest.add(row);
            } else {
                groups.computeIfAbsent(replacementText(row.finding()), key -> new ArrayList<>()).add(row);
            }
        }
        grouped.clear();
        var singles = new ArrayList<RecipeListRow>();
        groups.forEach((id, members) -> {
            if (members.size() == 1) {
                singles.addAll(members);
                return;
            }
            var findings = members.stream().map(RecipeRow::finding).toList();
            top.add(new RecipeHeader(id, findings.get(0).hardcodedItem(),
                    StagedChanges.plainTag(findings.get(0).suggestedTag()), findings));
            top.addAll(members);
            grouped.addAll(findings);
        });
        top.addAll(singles);
        top.addAll(rest);
        return top;
    }

    private static String replacementText(HardcodedRecipeFinding finding) {
        return finding.hardcodedItem() + " -> #" + StagedChanges.plainTag(finding.suggestedTag());
    }

    private Stream<RecipeRow> recipeRows() {
        return recipeList.rows().stream().filter(RecipeRow.class::isInstance).map(RecipeRow.class::cast);
    }

    private Stream<HardcodedRecipeFinding> fixableRecipes() {
        return recipeRows().map(RecipeRow::finding).filter(this::fixable);
    }

    private boolean fixable(TagRow row) {
        return !row.values().isEmpty();
    }

    private boolean fixable(HardcodedRecipeFinding finding) {
        return finding != null && finding.rewritable();
    }

    private boolean allSelected() {
        return tab == Tab.ITEMS
                ? itemList.rows().stream().filter(this::fixable).allMatch(row -> staged.hasTag(row.tag(), row.values()))
                : fixableRecipes().allMatch(staged::hasRewrite);
    }

    private void toggleAll() {
        boolean add = !allSelected();
        edit(() -> {
            if (tab == Tab.ITEMS) {
                itemList.rows().stream().filter(this::fixable).forEach(row -> staged.setTag(row.tag(), row.values(), add));
            } else {
                fixableRecipes().forEach(finding -> staged.setRewrite(finding, add));
            }
        });
    }

    private void updateButtons() {
        tabButtons.forEach((value, button) -> label(button, titleCase(value.name().toLowerCase(Locale.ROOT))));
        boolean hasPlan = payload.applyState().plan() != null;
        serverButtons.forEach((type, button) -> active(button, pending == null && editingFluid == null && switch (type) {
            case UNDO -> payload.applyState().canUndo();
            case UNDO_COMPANION_CONFIG -> payload.canUndoCompanionConfig();
            case APPLY -> stagedTotal > 0 || hasPlan;
            case RESET -> hasPlan || payload.applyState().canUndo();
            case EXPORT_PROJECT, IMPORT_PROJECT -> !projectName.isEmpty();
            case SAVE_COMPANION_CONFIG -> staged.everyCompatCount() + staged.almostUnifiedCount() > 0;
            case CLEAR_DRAFT -> dirty || hasDraft || stagedTotal > 0;
            default -> true;
        }));
        label(serverButtons.get(ActionType.APPLY), confirmApply ? "Apply anyway" : "Apply");
        if (inspectAction != null) {
            var bridge = diagnostics.bridge(inspected);
            boolean added = bridge != null && staged.hasTag(bridge.tag(), List.of(bridge.suggestedBridgeTag()));
            label(inspectAction, bridge != null ? (added ? "Unstage bridge" : "Stage bridge")
                    : canOpenRecipe() ? "Open recipe" : diagnostics.hasFluidRecipes(inspected) ? "Find recipes" : "Evidence");
            active(inspectAction, pending == null && (bridge != null || canOpenRecipe() || diagnostics.hasFluidRecipes(inspected)));
        }
        if (selectAll != null) {
            boolean any = tab == Tab.ITEMS ? itemList.rows().stream().anyMatch(this::fixable)
                    : fixableRecipes().findAny().isPresent();
            active(selectAll, any && pending == null);
            label(selectAll, any && allSelected() ? "Clear shown" : "Select shown");
        }
        RecipeGridInfo grid = selectedGrid();
        if (tab == Tab.RECIPES && !pickerOpen()) {
            var fluids = grid == null ? List.<RecipeFluids.Stack>of() : grid.fluids();
            if (fluids != fluidList.rows()) fluidList.scrollTo(0);
            fluidList.rows(fluids);
            int y = previewY() + RECIPE_HEIGHT + 27;
            fluidList.bounds(sideX, y, sideWidth, Math.min(bottom - y, fluids.size() * FLUID_ROW));
        }
        if (decrement != null) {
            boolean canEdit = canEditOutput(grid);
            int count = grid == null ? 0 : staged.outputCount(grid.recipeId(), grid.outputCount());
            active(decrement, canEdit && count > 1);
            active(increment, canEdit && count < grid.outputLimit());
        }
        if (disableRecipe != null) {
            active(disableRecipe, !isBusy() && grid != null);
            label(disableRecipe, grid != null && staged.isRemoved(grid.recipeId()) ? "Enable" : "Disable");
            active(revertRecipe, !isBusy() && grid != null && staged.touches(grid.recipeId()));
        }
        if (dropModClashes != null && selectedConflict instanceof CollisionRow collision) {
            boolean all = dropRecipes.stream().allMatch(staged::isRemoved);
            String text = (all ? "Re-enable " : "Drop ") + dropRecipes.size() + " from " + modName(collision.self().mod());
            if (host.textWidth(text) + LABEL_PADDING > sideWidth) text = (all ? "Re-enable all " : "Drop all ") + dropRecipes.size();
            label(dropModClashes, text);
            active(dropModClashes, pending == null && shownConflict() != null);
        }
        if (editingFluid != null && stageFluid != null) {
            boolean editable = canEditFluid(grid, editingFluid);
            active(resetSlot, editable && staged.fluidEdit(grid.recipeId(), editingFluid) != null);
            active(stageFluid, editable && validFluidChange(grid));
        } else if (resetSlot != null) {
            active(resetSlot, canEditInputs(grid) && staged.slotReplacement(grid.recipeId(), editingSlot) != null);
        }
        if (formatButton != null) {
            boolean kubeJs = staged.format().equals("kubejs");
            label(formatButton, kubeJs ? "KubeJS" : "Format: Datapack");
            // A draft from another pack can need KubeJS, so leave a way back to Datapack.
            active(formatButton, pending == null && (payload.kubeJsInstalled() || kubeJs));
        }
    }

    /**
     * Call after native widgets have had a chance to handle the key. The key name is what the user's keyboard layout
     * prints on it, or null: key codes alone would swap Z and Y on German keyboards.
     */
    public boolean keyPressed(int keyCode, int modifiers, String keyName) {
        if (editingFluid != null && (keyCode == 257 || keyCode == 335)) {
            saveFluid(false);
            return true;
        }
        if (keyCode == 257 || keyCode == 335) return toggleSelected(); // Enter
        boolean control = (modifiers & (2 | 8)) != 0 && (modifiers & 4) == 0; // Ctrl or Command, without Alt
        if (control) {
            char key = keyName != null && keyName.matches("[a-zA-Z]") ? Character.toUpperCase(keyName.charAt(0)) : (char) keyCode;
            boolean shift = (modifiers & 1) != 0;
            // Undoing the patch while someone types would be a nasty surprise.
            if ((key == 'Z' || key == 'Y') && host.isTextBoxFocused()) return true;
            if (key == 'Z' && !shift) {
                step(edits, undone, "No more edits to undo.");
                return true;
            }
            if (key == 'Y' || key == 'Z') {
                step(undone, edits, "No edits to redo.");
                return true;
            }
            if (key == 'F' && hasSearch()) {
                host.focusTextBox("search");
                return true;
            }
            if (key == 'S') {
                if (editingFluid != null) say("Stage the fluid edit first.", GOLD);
                else if (pending == null) send(ActionType.SAVE_DRAFT);
                return true;
            }
            if (key == 'C' && hoverId != null) {
                host.copyToClipboard(hoverId);
                say("Copied " + hoverId, GRAY);
                return true;
            }
        }
        return keyPressed(keyCode);
    }

    /** Call before native widgets, which would move the focus between buttons instead. */
    public boolean arrowPressed(int keyCode) {
        int page = activeLists().get(0).rowsPerPage();
        int by = switch (keyCode) {
            case 264 -> 1;
            case 265 -> -1;
            case 266 -> -page;
            case 267 -> page;
            default -> 0;
        };
        if (by == 0 || tab == Tab.DRAFT || pickerOpen()) return false;
        switch (tab) {
            case ITEMS -> {
                selectedItem = itemList.step(selectedItem, by, row -> true);
                itemList.reveal(selectedItem);
            }
            case RECIPES -> {
                selectedRecipe = (RecipeRow) recipeList.step(selectedRecipe, by, RecipeRow.class::isInstance);
                recipeList.reveal(selectedRecipe);
            }
            case CONFLICTS -> {
                var row = conflictList.step(selectedConflict, by, value -> !(value instanceof ConflictHeader));
                conflictList.reveal(row);
                if (row != null && !row.equals(selectedConflict)) {
                    select(row);
                    rebuildWidgets();
                }
            }
            case WOOD -> {
                var row = woodList.step(selectedWoodSet(), by, value -> true);
                woodList.reveal(row);
                if (row != null) selectedWood = row.woodId();
            }
            case DIAGNOSE -> {
                var row = diagnosticsList.step(inspected, by, value -> true);
                diagnosticsList.reveal(row);
                inspect(row);
            }
            case DRAFT -> { }
        }
        // Otherwise Enter would press the last clicked button, and Ctrl+Z would stay with the search box.
        host.focusTextBox(null);
        updateButtons();
        return true;
    }

    private WoodMatrix.WoodSet selectedWoodSet() {
        return woodList.rows().stream().filter(row -> row.woodId().equals(selectedWood)).findFirst().orElse(null);
    }

    private boolean toggleSelected() {
        // People press Enter after a search. That must not change the patch.
        if (pickerOpen() || host.isTextBoxFocused()) return false;
        switch (tab) {
            case ITEMS -> {
                if (selectedItem != null && itemList.rows().contains(selectedItem)) {
                    itemList.reveal(selectedItem);
                    toggleItem(selectedItem);
                }
            }
            case RECIPES -> {
                if (selectedRecipe != null) {
                    recipeList.reveal(selectedRecipe);
                    toggleRecipe(selectedRecipe);
                }
            }
            case CONFLICTS -> {
                if (selectedConflict != null && conflictList.rows().contains(selectedConflict)) {
                    conflictList.reveal(selectedConflict);
                    toggleConflict(selectedConflict);
                }
            }
            case WOOD -> {
                var row = selectedWoodSet();
                if (row != null) {
                    woodList.reveal(row);
                    toggleWood(row);
                }
            }
            case DIAGNOSE -> diagnosticAction();
            case DRAFT -> {
                return false;
            }
        }
        return true;
    }

    /** Toggles a row, or with Shift gives every row since the last toggled one the state of that one. */
    private <T> void toggle(ScrollList<T> list, T row, Predicate<T> enabled, Predicate<T> on, BiConsumer<T, Boolean> set) {
        if (pending != null) return;
        var rows = list.rows();
        int from = host.isShiftDown() && anchor != null ? rows.indexOf(anchor) : -1;
        int to = rows.indexOf(row);
        if (from >= 0 && to >= 0) {
            boolean add = on.test(rows.get(from));
            var range = rows.subList(Math.min(from, to), Math.max(from, to) + 1).stream().filter(enabled).toList();
            edit(() -> range.forEach(member -> set.accept(member, add)));
        } else if (enabled.test(row)) {
            boolean add = !on.test(row);
            anchor = row;
            edit(() -> set.accept(row, add));
        }
    }

    private void toggleItem(TagRow row) {
        toggle(itemList, row, this::fixable, member -> staged.hasTag(member.tag(), member.values()),
                (member, add) -> staged.setTag(member.tag(), member.values(), add));
    }

    private void toggleRecipe(RecipeRow row) {
        toggle(recipeList, row, member -> member instanceof RecipeRow recipe && fixable(recipe.finding()),
                member -> staged.hasRewrite(((RecipeRow) member).finding()),
                (member, add) -> staged.setRewrite(((RecipeRow) member).finding(), add));
    }

    private void toggleWood(WoodMatrix.WoodSet row) {
        toggle(woodList, row, member -> payload.everyCompat().installed(),
                member -> staged.woodEnabled(namespace(member.woodId()), WoodOrigins.path(member.woodId())),
                (member, on) -> staged.setWood(namespace(member.woodId()), WoodOrigins.path(member.woodId()), on));
    }

    private void toggleConflict(ConflictRow row) {
        if (row instanceof CollisionRow collision) {
            edit(() -> {
                if (staged.isRemoved(collision.recipe())) staged.setRemoved(collision.recipe(), false);
                else disable(Set.of(collision.recipe()));
            });
        } else if (row instanceof GroupRow group) {
            List<String> ids = StagedChanges.itemIds(group.group());
            String tag = group.group().suggestedTag();
            edit(() -> staged.setTag(tag, ids, !staged.hasTag(tag, ids)));
        }
    }

    public boolean keyPressed(int keyCode) {
        if (keyCode != 256) return false; // Escape
        if (pickerOpen()) closePicker();
        else onClose();
        return true;
    }

    private boolean hasSearch() {
        return tab != Tab.DRAFT && !pickerOpen();
    }

    private void onClose() {
        if (dirty && !closeWarned) {
            closeWarned = true;
            say(pending == null ? "Unsaved changes. Close again to discard."
                    : "Still waiting for the server. Close again to leave.", GOLD);
            return;
        }
        host.closeScreen();
    }

    // Input

    /** Call after native widgets have had a chance to handle the click. */
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 1 && hasSearch() && inside(mouseX, mouseY, left, top, searchWidth, 16)) {
            searches.put(tab, "");
            rebuildWidgets();
            host.focusTextBox("search");
            return true;
        }
        if (button != 0) {
            return false;
        }
        for (ScrollList<?> list : activeLists()) {
            if (list.startDrag(mouseX, mouseY)) {
                return true;
            }
        }
        switch (tab) {
            case ITEMS -> {
                TagRow row = itemList.rowAt(mouseX, mouseY);
                if (row != null) {
                    selectedItem = row;
                    toggleItem(row);
                }
            }
            case RECIPES -> clickRecipes(mouseX, mouseY);
            case CONFLICTS -> clickConflicts(mouseX, mouseY);
            case WOOD -> clickWood(mouseX, mouseY);
            case DIAGNOSE -> {
                var row = diagnosticsList.rowAt(mouseX, mouseY);
                if (row != null) {
                    inspect(row);
                    updateButtons();
                }
            }
            case DRAFT -> {
                if (reviewing) return true;
                var entry = stagedList.rowAt(mouseX, mouseY);
                if (entry != null && mouseX < stagedList.x() + REMOVE_AREA) {
                    edit(entry.remove());
                }
            }
        }
        return true;
    }

    private void clickConflicts(double mouseX, double mouseY) {
        ConflictRow row = conflictList.rowAt(mouseX, mouseY);
        if (row != null && !(row instanceof ConflictHeader)) {
            boolean changed = !row.equals(selectedConflict) || dropModClashes == null;
            select(row);
            if (changed) rebuildWidgets();
            if (mouseX < left + CHECKBOX_AREA) toggleConflict(row);
            return;
        }
        if (shownConflict() instanceof GroupRow group && unifiable(group.group())) {
            var item = groupList.rowAt(mouseX, mouseY);
            if (item != null && !item.modId().equals(staged.preferredMod(group.group()))) {
                edit(() -> {
                    if (!staged.prefer(group.group(), item.modId())) {
                        say("Almost Unified always prefers vanilla items.", GOLD);
                    }
                });
            }
        }
    }

    private void clickWood(double mouseX, double mouseY) {
        var wood = woodList.rowAt(mouseX, mouseY);
        if (wood != null) {
            selectedWood = wood.woodId();
            if (mouseX < left + CHECKBOX_AREA) toggleWood(wood);
            return;
        }
        EntryRow entry = entryList.rowAt(mouseX, mouseY);
        if (entry != null && payload.everyCompat().installed()) {
            edit(() -> {
                boolean enable = !entryEnabled(entry);
                if (entry.name() != null) {
                    staged.setEntry(entry.mod(), entry.name(), enable);
                } else {
                    payload.everyCompat().entries().get(entry.mod()).keySet()
                            .forEach(name -> staged.setEntry(entry.mod(), name, enable));
                }
            });
        }
    }

    private boolean entryEnabled(EntryRow row) {
        return row.name() != null ? staged.entryEnabled(row.mod(), row.name())
                : payload.everyCompat().entries().get(row.mod()).keySet().stream()
                        .allMatch(name -> staged.entryEnabled(row.mod(), name));
    }

    private static String namespace(String id) {
        return id.substring(0, Math.max(0, id.indexOf(':')));
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        for (ScrollList<?> list : activeLists()) {
            if (list.drag(mouseY)) {
                return true;
            }
        }
        return false;
    }

    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        activeLists().forEach(ScrollList::stopDrag);
        return false;
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        for (ScrollList<?> list : activeLists()) {
            if (list.mouseScrolled(mouseX, mouseY, delta)) {
                return true;
            }
        }
        return false;
    }

    // Rendering

    public void render(int mouseX, int mouseY) {
        hoverItem = null;
        hoverText = List.of();
        hoverId = null;
        panel();
        switch (tab) {
            case ITEMS -> renderItems(mouseX, mouseY);
            case RECIPES -> renderRecipes(mouseX, mouseY);
            case CONFLICTS -> renderConflicts(mouseX, mouseY);
            case WOOD -> renderWood(mouseX, mouseY);
            case DIAGNOSE -> renderDiagnostics(mouseX, mouseY);
            case DRAFT -> renderDraft(mouseX, mouseY);
        }
        renderStatus(mouseX, mouseY);
        if (serverButtons.get(ActionType.UNDO).hovered(mouseX, mouseY)) {
            hoverText = lines("Undoes Apply. Ctrl+Z undoes edits.");
        }
        if (hoverItem != null || !hoverText.isEmpty()) {
            var tooltip = new ArrayList<String>();
            if (hoverItem != null) {
                hoverId = hoverItem;
                tooltip.add(itemName(hoverItem));
                tooltip.add(hoverItem);
            }
            tooltip.addAll(hoverText);
            host.renderTooltip(tooltip, mouseX, mouseY);
        }
    }

    private void panel() {
        host.fill(panelX - 1, panelY - 1, panelX + panelWidth + 1, panelY + panelHeight + 1, 0xFF000000);
        host.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, 0xFF34343A);
        bevel(panelX, panelY, panelWidth, panelHeight, 2, 0xFF7A7A80, 0xFF1C1C20);
        int tabWidth = contentWidth / Tab.values().length;
        int x = left + tab.ordinal() * tabWidth;
        host.fill(x + 2, panelY + 23, x + tabWidth - 4, panelY + 24, GOLD);
    }

    private void bevel(int x, int y, int width, int height, int size, int light, int dark) {
        host.fill(x, y, x + width, y + size, light);
        host.fill(x, y, x + size, y + height, light);
        host.fill(x + size, y + height - size, x + width, y + height, dark);
        host.fill(x + width - size, y + size, x + width, y + height, dark);
    }

    private void outline(int x, int y, int w, int h, int color) {
        bevel(x, y, w, h, 1, color, color);
    }

    private String fit(String text, int maxWidth) {
        if (host.textWidth(text) <= maxWidth) return text;
        String suffix = host.textWidth("...") <= maxWidth ? "..." : "";
        return text.substring(0, prefixLength(text, maxWidth - host.textWidth(suffix))) + suffix;
    }

    private boolean cut(String text, int maxWidth) {
        return host.textWidth(text) > maxWidth;
    }

    private int prefixLength(String text, int maxWidth) {
        int end = 0;
        while (end < text.length()) {
            int next = end + Character.charCount(text.codePointAt(end));
            if (host.textWidth(text.substring(0, next)) > maxWidth) break;
            end = next;
        }
        return end;
    }

    private List<String> wrap(String text, int maxWidth) {
        var lines = new ArrayList<String>();
        for (String paragraph : text.split("\n")) {
            String remaining = paragraph.strip();
            while (!remaining.isEmpty()) {
                int end = prefixLength(remaining, maxWidth);
                if (end == 0) break;
                if (end < remaining.length() && remaining.charAt(end) != ' ') {
                    int space = remaining.lastIndexOf(' ', end - 1);
                    if (space > 0) end = space;
                }
                lines.add(remaining.substring(0, end));
                remaining = remaining.substring(end).stripLeading();
            }
        }
        return lines;
    }

    private void text(String text, int x, int y, int maxWidth, int color) {
        host.drawString(fit(text, maxWidth), x, y, color, true);
    }

    /** Draws as many wrapped lines as fit and returns the next y. */
    private int wrapped(String text, int x, int y, int maxWidth, int maxY, int color) {
        for (String line : wrap(text, maxWidth)) {
            if (y + LINE > maxY) break;
            host.drawString(line, x, y, color, true);
            y += LINE;
        }
        return y;
    }

    private void checkbox(int x, int y, boolean checked, boolean enabled) {
        host.fill(x, y, x + 10, y + 10, enabled ? 0xFF101010 : 0xFF303030);
        outline(x, y, 10, 10, enabled ? 0xFFA0A0A0 : 0xFF505050);
        if (checked) {
            host.drawString("x", x + 3, y, enabled ? GREEN : GRAY, false);
        }
    }

    private static boolean inside(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    private static List<String> lines(String... values) {
        return Arrays.stream(values).filter(value -> value != null && !value.isEmpty())
                .toList();
    }

    private List<String> tooltipLines(String... values) {
        return Arrays.stream(values).filter(value -> value != null && !value.isBlank())
                .flatMap(value -> wrap(value, Math.min(280, width - 24)).stream()).toList();
    }

    private void empty(ScrollList<?> list, String text) {
        if (list.rows().isEmpty()) {
            boolean searching = tab != Tab.DRAFT && !searches.getOrDefault(tab, "").isBlank();
            text(searching ? "No matches." : text, list.x() + 6, list.y() + 6, list.rowWidth() - 12, GRAY);
        }
    }

    /** Rows only mention a score that calls for a closer look. */
    private static String lowConfidence(Double score) {
        return score == null || score >= 0.85 ? null : confidence(score);
    }

    /** The first few names, then how many more there are. */
    private static String some(Collection<String> names, int limit) {
        return names.stream().limit(limit).collect(Collectors.joining(", "))
                + (names.size() > limit ? " +" + (names.size() - limit) + " more" : "");
    }

    private static String confidence(double score) {
        return Math.round(score * 100) + "%";
    }

    private void findingTitle(String name, String score, int x, int y, int width) {
        if (score != null && width > 90) {
            int scoreWidth = host.textWidth(score);
            host.drawString(score, x + width - scoreWidth, y, AQUA, true);
            width -= scoreWidth + 5;
        }
        text(name, x, y, width, WHITE);
    }

    private void renderItems(int mouseX, int mouseY) {
        itemList.render(host, mouseX, mouseY, (row, x, y, width, hovered) -> {
            if (row.equals(selectedItem)) host.fill(x, y, x + width, y + ROW, 0x503B8391);
            checkbox(x + 3, y + 6, staged.hasTag(row.tag(), row.values()) && fixable(row), fixable(row));
            String icon = row.icon() == null ? null : cycle(List.of(row.icon()));
            drawItem(icon, x + 17, y + 3);
            findingTitle(row.title(), lowConfidence(row.confidence()), x + 37, y + 2, width - 40);
            boolean bridge = fixable(row) && row.values().get(0).startsWith("#");
            text(!fixable(row) ? "Empty tag, no known fix" : bridge ? "add " + row.values().get(0)
                    : shortTag("#" + row.tag()), x + 37, y + 12, width - 40, fixable(row) ? AQUA : RED);
            if (hovered) {
                hoverId = icon == null ? "#" + row.tag() : icon;
                if (mouseX >= x + CHECKBOX_AREA && mouseX < x + 35) {
                    hoverItem = icon;
                } else {
                    // The reason of a broken tag already has the count, including recipes without a grid.
                    int uses = row.confidence() == null ? 0
                            : recipeHints.computeIfAbsent(row.tag(), this::acceptingRecipes).size();
                    hoverText = tooltipLines(row.reason(), uses == 0 ? null : usedBy(uses));
                }
            }
        });
        empty(itemList, "Every item is tagged.");
    }

    private static String usedBy(int recipes) {
        return "Used by " + recipes + (recipes == 1 ? " recipe" : " recipes");
    }

    /** Enabled recipes with the tag itself as an input. A recipe that names one item of the tag is not among them. */
    private List<String> acceptingRecipes(String tag) {
        String selector = "#" + tag;
        return grids.values().stream().filter(grid -> !staged.isRemoved(grid.recipeId()) && usesTag(grid, selector)).map(RecipeGridInfo::recipeId).toList();
    }

    private boolean usesTag(RecipeGridInfo grid, String selector) {
        for (int slot = 0; slot < 9; slot++) {
            String exact = staged.slotReplacement(grid.recipeId(), slot);
            if (exact != null) {
                if (selector.equals(exact)) return true;
                continue;
            }
            for (String input : grid.slots3x3().get(slot)) {
                String replacement = staged.replacement(grid.recipeId(), input);
                if (selector.equals(replacement == null ? input : replacement)) return true;
            }
        }
        return false;
    }

    private void initRecipeControls() {
        if (editingFluid != null) {
            int y = top + 59;
            int third = (sideWidth - 4) / 3;
            stageFluid = button("fluid.stage", "Stage", sideX, y, third, () -> saveFluid(false));
            resetSlot = button("slot.reset", "Reset", sideX + third + 2, y, third, () -> saveFluid(true));
            button("slot.back", "Back", sideX + (third + 2) * 2, y, sideWidth - (third + 2) * 2, this::closePicker);
            int label = host.textWidth(RecipeFluids.editUnit(payload.report().loader()));
            host.addTextBox("fluid.amount", sideX + 1, y - 18, sideWidth - label - 7, 14,
                    "Amount", fluidAmount, text -> {
                        fluidAmount = text;
                        if (serverButtons.containsKey(ActionType.APPLY)) updateButtons();
                    });
            host.addTextBox("slot.search", sideX + 1, y + 22, sideWidth - 2, 14,
                    editingFluid.output() ? "Find a fluid" : "Find fluid or #tag", pickerQuery, this::filterPicker);
        } else if (editingSlot != null) {
            int y = top + 39;
            button("slot.back", "Back", sideX + sideWidth - 44, y, 44, this::closePicker);
            resetSlot = button("slot.reset", "Reset", sideX + sideWidth - 94, y, 46, () -> setSlot(null));
            host.addTextBox("slot.search", sideX + 1, y + 22, sideWidth - 2, 14,
                    "Find item or #tag", pickerQuery, this::filterPicker);
        } else if (!grids.isEmpty()) {
            int x = previewX() + 103;
            int y = previewY();
            decrement = button("output.minus", "-", x, y + 34, 20, () -> stepOutput(-1));
            increment = button("output.plus", "+", x, y + 12, 20, () -> stepOutput(1));
            if (tab == Tab.RECIPES) {
                int half = (RECIPE_WIDTH - 4) / 2;
                int rowY = y + RECIPE_HEIGHT + 4;
                // Act on whatever is selected at click time; the selection changes without a widget rebuild.
                disableRecipe = button("recipe.disable", "Disable", previewX(), rowY, half, () -> {
                    RecipeGridInfo grid = selectedGrid();
                    if (grid != null) edit(() -> staged.setRemoved(grid.recipeId(), !staged.isRemoved(grid.recipeId())));
                });
                revertRecipe = button("recipe.revert", "Revert", previewX() + half + 4, rowY, half, () -> {
                    RecipeGridInfo grid = selectedGrid();
                    if (grid != null) edit(() -> staged.revert(grid.recipeId()));
                });
            }
        }
    }

    /** One click for "keep mod A's version": disables every recipe of the selected mod that clashes with the other mod. */
    /** The selected conflict, or null while the search hides it. */
    private ConflictRow shownConflict() {
        return conflictList.rows().contains(selectedConflict) ? selectedConflict : null;
    }

    private void initConflictControls() {
        if (!(selectedConflict instanceof CollisionRow collision)) return;
        dropRecipes = modClashes(collision);
        if (dropRecipes.isEmpty()) return;
        dropModClashes = button("conflict.dropmod", "", sideX, previewY() + RECIPE_HEIGHT + 4, sideWidth, () -> edit(() -> {
            if (dropRecipes.stream().allMatch(staged::isRemoved)) dropRecipes.forEach(recipe -> staged.setRemoved(recipe, false));
            else disable(dropRecipes);
        }));
    }

    /** The other mods whose recipes clash with the selected recipe itself. */
    private static Set<String> rivalMods(CollisionRow row) {
        String recipe = row.recipe();
        return row.clash().findings().stream().filter(f -> f.recipeA().equals(recipe) || f.recipeB().equals(recipe))
                .map(f -> f.recipeA().equals(recipe) ? f.modB() : f.modA()).filter(mod -> !mod.equals(row.self().mod()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** Recipes of the selected mod that clash with its rival mods. Leaves one where the mod only clashes with itself. */
    private Set<String> modClashes(CollisionRow row) {
        String mod = row.self().mod();
        var rivals = rivalMods(row);
        var recipes = new LinkedHashSet<String>();
        for (var f : payload.report().recipeCollisions()) {
            if (f.modA().equals(mod) && rivals.contains(f.modB())) recipes.add(f.recipeA());
            else if (f.modB().equals(mod) && rivals.contains(f.modA())) recipes.add(f.recipeB());
        }
        for (var clash : clashes) {
            var ids = clash.recipes().stream().map(Clashing::recipe).toList();
            if (recipes.containsAll(ids)) recipes.remove(ids.get(0).equals(row.recipe()) ? ids.get(1) : ids.get(0));
        }
        return recipes;
    }

    private RecipeGridInfo selectedGrid() {
        return selectedRecipe == null ? null : grids.get(selectedRecipe.id());
    }

    private boolean canEditInputs(RecipeGridInfo grid) {
        return grid != null && !Boolean.FALSE.equals(grid.editableInputs()) && canEditRecipe(grid);
    }

    private boolean canEditOutput(RecipeGridInfo grid) {
        return grid != null && !Boolean.FALSE.equals(grid.editableOutput()) && canEditRecipe(grid);
    }

    private boolean canEditRecipe(RecipeGridInfo grid) {
        if (selectedRecipe == null || grid == null || !selectedRecipe.id().equals(grid.recipeId())) return false;
        var finding = selectedRecipe.finding();
        return !isBusy() && !staged.isRemoved(grid.recipeId()) && (finding == null || finding.rewritable());
    }

    private boolean canEditFluid(RecipeGridInfo grid, RecipeFluids.Stack fluid) {
        return fluid != null && fluid.editable() && payload.diagnostics().fluids().available() && canEditRecipe(grid)
                && grid.fluids().contains(fluid);
    }

    private boolean pickerOpen() {
        return editingSlot != null || editingFluid != null;
    }

    private int recipeIndent(RecipeRow row) {
        return grouped.contains(row.finding()) ? GROUP_INDENT : 0;
    }

    private void clickRecipes(double mouseX, double mouseY) {
        RecipeListRow clicked = recipeList.rowAt(mouseX, mouseY);
        if (clicked instanceof RecipeHeader header) {
            var fixable = header.findings().stream().filter(this::fixable).toList();
            if (mouseX < left + CHECKBOX_AREA && !fixable.isEmpty()) {
                boolean add = !fixable.stream().allMatch(staged::hasRewrite);
                edit(() -> fixable.forEach(finding -> staged.setRewrite(finding, add)));
            }
            return;
        }
        if (clicked instanceof RecipeRow row) {
            selectedRecipe = row;
            if (pickerOpen()) closePicker();
            int checkX = left + recipeIndent(row);
            if (mouseX >= checkX && mouseX < checkX + CHECKBOX_AREA) toggleRecipe(row);
            updateButtons();
            return;
        }
        RecipeGridInfo grid = selectedGrid();
        if (!canEditRecipe(grid)) return;
        if (pickerOpen()) {
            PickerRow choice = pickerList.rowAt(mouseX, mouseY);
            if (choice == null) return;
            if (editingFluid != null) {
                fluidTarget = choice.id();
                updateButtons();
                host.playClickSound();
            } else {
                setSlot(choice.id().startsWith("#") ? choice.id() : "item:" + choice.id());
            }
            return;
        }
        var fluid = fluidList.rowAt(mouseX, mouseY);
        if (fluid == null && inside(mouseX, mouseY, previewX() + 81, previewY() + 24, 18, 18)) {
            fluid = grid.primaryFluid();
        }
        if (fluid != null) {
            openFluidPicker(grid, fluid);
            return;
        }
        for (SlotBox slot : inputSlots(grid)) {
            if (inside(mouseX, mouseY, slot.x() - 1, slot.y() - 1, 18, 18)) {
                var input = grid.inputFluid(slot.index());
                if (input != null) openFluidPicker(grid, input);
                else if (grid.canEditItem(slot.index())) openPicker(slot.index());
                return;
            }
        }
    }

    private void openFluidPicker(RecipeGridInfo grid, RecipeFluids.Stack fluid) {
        if (!canEditFluid(grid, fluid)) return;
        editingFluid = fluid;
        var change = staged.fluidEdit(grid.recipeId(), fluid);
        fluidTarget = change == null ? fluid.selector() : change.to();
        fluidAmount = String.valueOf(change == null ? fluid.amount() : change.amount());
        filterPicker("");
        rebuildWidgets();
        host.playClickSound();
    }

    private int fluidQuantity() {
        if (fluidAmount == null || fluidAmount.isBlank()) return 0;
        try {
            return Math.max(0, Integer.parseInt(fluidAmount.strip()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private boolean validFluidChange(RecipeGridInfo grid) {
        int amount = fluidQuantity();
        if (amount == 0 || !payload.diagnostics().fluids().contains(fluidTarget)
                || editingFluid.output() && fluidTarget.startsWith("#")) return false;
        var current = staged.fluidEdit(grid.recipeId(), editingFluid);
        return current == null ? !fluidTarget.equals(editingFluid.selector()) || amount != editingFluid.amount()
                : !fluidTarget.equals(current.to()) || amount != current.amount();
    }

    private void saveFluid(boolean reset) {
        RecipeGridInfo grid = selectedGrid();
        if (!canEditFluid(grid, editingFluid) || !reset && !validFluidChange(grid)) return;
        edit(() -> staged.setFluid(grid.recipeId(), editingFluid, reset ? null : fluidTarget, fluidQuantity()));
        closePicker();
    }

    private void openPicker(int slot) {
        editingSlot = slot;
        pickerQuery = "";
        filterPicker("");
        rebuildWidgets();
        host.playClickSound();
    }

    private void closePicker() {
        editingSlot = null;
        editingFluid = null;
        rebuildWidgets();
    }

    private void filterPicker(String text) {
        List<PickerRow> choices;
        if (editingFluid != null) {
            var fluids = payload.diagnostics().fluids();
            choices = new ArrayList<>();
            if (!editingFluid.output()) fluids.tags().keySet().stream().sorted()
                    .map(tag -> "#" + tag).filter(fluids::contains)
                    .forEach(tag -> choices.add(new PickerRow(tag, tag)));
            fluids.buckets().keySet().stream().filter(fluids::contains).sorted()
                    .forEach(id -> choices.add(new PickerRow(id, fluidName(id))));
        } else if (pickerCatalog == null) {
            var tags = new LinkedHashSet<String>();
            host.allTagIds().forEach(tag -> tags.add(StagedChanges.plainTag(tag)));
            tags.addAll(stagedMembers.keySet());
            choices = new ArrayList<>();
            // An empty tag (one that failed to load, or that only exists as a name) would make the recipe uncraftable.
            tags.stream().sorted().filter(tag -> !tagMembers(tag).isEmpty())
                    .forEach(tag -> choices.add(new PickerRow("#" + tag, "#" + tag)));
            host.allItemIds().stream().filter(id -> !id.equals("minecraft:air")).distinct().sorted()
                    .forEach(id -> choices.add(new PickerRow(id, itemName(id))));
            pickerCatalog = List.copyOf(choices);
        } else {
            choices = pickerCatalog;
        }
        pickerQuery = text;
        String query = text.strip().toLowerCase(Locale.ROOT);
        // A tag like #minecraft:water may also accept chocolate. Keep the exact selector ahead of it.
        pickerList.rows(query.isEmpty() ? choices : choices.stream()
                .filter(row -> row.id().contains(query) || row.name().toLowerCase(Locale.ROOT).contains(query))
                .sorted(Comparator.comparingInt(row -> row.id().equals(query) ? 0
                        : row.name().equalsIgnoreCase(query) ? 1 : 2)).toList());
        pickerList.scrollTo(0);
    }

    private void setSlot(String target) {
        RecipeGridInfo grid = selectedGrid();
        if (!canEditInputs(grid) || editingSlot == null || !grid.canEditItem(editingSlot)) return;
        int slot = editingSlot;
        List<String> candidates = grid.slots3x3().get(slot);
        String original = candidates.isEmpty() ? null : candidates.get(0);
        edit(() -> staged.setSlot(grid.recipeId(), slot, original, target));
    }

    private void stepOutput(int delta) {
        RecipeGridInfo grid = selectedGrid();
        if (!canEditOutput(grid)) return;
        int current = staged.outputCount(grid.recipeId(), grid.outputCount());
        int count = Math.max(1, Math.min(grid.outputLimit(), current + delta));
        if (count != current) {
            edit(() -> staged.setOutputCount(grid.recipeId(), count == grid.outputCount() ? null : count));
        }
    }

    private void renderRecipes(int mouseX, int mouseY) {
        recipeList.render(host, mouseX, mouseY, (listRow, x, y, width, hovered) -> {
            if (listRow instanceof RecipeHeader header) {
                renderRecipeHeader(header, x, y, width, hovered);
                return;
            }
            var row = (RecipeRow) listRow;
            HardcodedRecipeFinding finding = row.finding();
            int indent = recipeIndent(row);
            if (indent > 0) {
                host.fill(x + 7, y, x + 8, y + ROW, 0xFF427188);
                x += indent;
                width -= indent;
            }
            if (row.equals(selectedRecipe)) outline(x, y, width, ROW, GOLD);
            if (finding != null) checkbox(x + 3, y + 6, staged.hasRewrite(finding), fixable(finding));
            var grid = grids.get(row.id());
            var primary = grid == null ? null : grid.primaryFluid();
            String icon = itemIcon(grid == null ? row.result() : grid.outputItemId());
            if (primary != null) drawFluidIcon(shownFluid(grid, primary), x + 17, y + 3);
            else drawItem(icon, x + 17, y + 3);
            String note = recipeNotes.getOrDefault(row, "");
            if (primary != null) note = fluidAmount(grid, primary) + (note.isBlank() ? "" : " · " + note);
            String details = finding == null || grouped.contains(finding) ? note
                    : itemName(finding.hardcodedItem()) + " -> " + anyTag(StagedChanges.plainTag(finding.suggestedTag()));
            if (staged.isRemoved(row.id())) details = note.isEmpty() ? "Disabled" : "Disabled - " + note;
            findingTitle(recipeTitle(row), finding == null ? null : lowConfidence(finding.confidence()),
                    x + 37, y + (details.isEmpty() ? 7 : 2), width - 40);
            text(details, x + 37, y + 12, width - 40, staged.isRemoved(row.id()) ? 0xFFFF5555
                    : finding == null && staged.touches(row.id()) ? GOLD : fixable(finding) && !grouped.contains(finding) ? AQUA : GRAY);
            if (hovered) {
                hoverId = row.id();
                if (primary != null && mouseX >= x + CHECKBOX_AREA && mouseX < x + 35) {
                    fluidTooltip(grid, primary, false);
                } else if (mouseX >= x + CHECKBOX_AREA && mouseX < x + 35) hoverItem = icon;
                else hoverText = tooltipLines(row.id(),
                        finding != null && !fixable(finding) ? NO_SOURCE : null);
            }
        });
        empty(recipeList, "No recipes to review.");
        if (pickerOpen()) {
            renderPicker(mouseX, mouseY);
        } else if (selectedRecipe != null) {
            var finding = selectedRecipe.finding();
            int y = renderRecipe(selectedRecipe.id(), selectedRecipe.result(), finding, mouseX, mouseY);
            if (!fluidList.rows().isEmpty()) {
                renderFluids(selectedGrid(), mouseX, mouseY);
                y += fluidList.rows().size() * FLUID_ROW + 3;
            }
            if (selectedGrid() != null && selectedGrid().missingSource() && !staged.isRemoved(selectedRecipe.id())) {
                wrapped("Read only. No recipe JSON was found. Check the mod or script that adds it.",
                        sideX, y, sideWidth, bottom, GRAY);
            } else if (finding != null) {
                y = renderSuggestion(finding, y, mouseX, mouseY);
                String score = lowConfidence(finding.confidence());
                wrapped((score == null ? "" : score + " confidence. ") + finding.reason(),
                        sideX, y, sideWidth, bottom, GRAY);
            } else if (!fluidList.rows().isEmpty() && y + LINE <= bottom && !staged.isRemoved(selectedRecipe.id())) {
                boolean writable = fluidList.rows().stream().anyMatch(fluid -> canEditFluid(selectedGrid(), fluid));
                boolean item = canEditInputs(selectedGrid()) && inputSlots(selectedGrid()).stream()
                        .anyMatch(slot -> selectedGrid().canEditItem(slot.index()));
                String hint = writable ? (item ? "Click an item or fluid" : "Click a fluid to edit it")
                        : (item ? "Click an item to edit it" : "Read-only fluid data");
                text(hint, sideX, y + 1, sideWidth, GRAY);
            } else if (fluidList.rows().isEmpty() && y + LINE <= bottom && canEditInputs(selectedGrid())
                    && inputSlots(selectedGrid()).stream().anyMatch(slot -> selectedGrid().canEditItem(slot.index()))) {
                text("Click an input to edit it", sideX, y + 1, sideWidth, GRAY);
            }
        }
    }

    private static String anyTag(String tag) {
        String path = WoodOrigins.path(tag);
        int slash = path.lastIndexOf('/');
        if (slash > 0) path = path.substring(slash + 1) + " " + path.substring(0, slash);
        return "any " + path.replace('_', ' ').replace('/', ' ');
    }

    private void renderRecipeHeader(RecipeHeader header, int x, int y, int width, boolean hovered) {
        host.fill(x, y, x + width, y + ROW, hovered ? 0xFF2C5769 : 0xFF1C3948);
        host.fill(x, y, x + 2, y + ROW, AQUA);
        long fixable = header.findings().stream().filter(this::fixable).count();
        long selected = header.findings().stream().filter(this::fixable).filter(staged::hasRewrite).count();
        checkbox(x + 3, y + 6, fixable > 0 && selected == fixable, fixable > 0);
        drawItem(itemIcon(header.item()), x + 17, y + 3);
        String change = itemName(header.item()) + " -> " + anyTag(header.tag());
        String count = header.findings().size() + " recipes";
        String title = change + " (" + count + ")";
        boolean split = cut(title, width - 40);
        text(split ? change : title, x + 37, y + 2, width - 40, AQUA);
        String mod = headerMod(header);
        String status = fixable == 0 ? "Read only" : selected == 0 ? "Check to select all"
                : selected == fixable && fixable == header.findings().size() ? "All selected" : selected + " selected";
        String detail = split ? count + (selected > 0 ? ", " + status : "") : status;
        text(detail, x + 37, y + 12, width - 40, WHITE);
        if (mod != null) {
            int used = host.textWidth(detail + "  ");
            String name = fit(modName(mod), Math.max(0, width - 40 - used));
            host.drawString(name, x + width - 3 - host.textWidth(name), y + 12, GRAY, true);
        }
        if (hovered) {
            hoverId = "#" + header.tag();
            hoverText = tooltipLines(title, header.id(), fixable == 0 ? NO_SOURCE
                    : "Checkbox changes " + fixable + (fixable == 1 ? " editable recipe" : " editable recipes"));
        }
    }

    private int renderSuggestion(HardcodedRecipeFinding finding, int y, int mouseX, int mouseY) {
        if (y + 18 > bottom) return y;
        String from = finding.hardcodedItem();
        String stagedTarget = staged.replacement(finding.recipeId(), from);
        String target = stagedTarget == null ? "#" + StagedChanges.plainTag(finding.suggestedTag()) : stagedTarget;
        drawItem(itemIcon(from), sideX + 2, y);
        host.drawString("->", sideX + 23, y + 5, WHITE, true);
        drawItem(cycle(List.of(target)), sideX + 38, y);
        String shown = target.startsWith("#") ? anyTag(target.substring(1)) : itemName(target);
        text(shown, sideX + 58, y + 5, sideWidth - 58, AQUA);
        if (inside(mouseX, mouseY, sideX, y, sideWidth, 18)) {
            hoverId = target;
            if (mouseX < sideX + 20) hoverItem = itemIcon(from);
            else hoverText = tooltipLines(target);
        }
        return y + 20;
    }

    private void renderPicker(int mouseX, int mouseY) {
        if (editingFluid != null) {
            String unit = RecipeFluids.editUnit(payload.report().loader());
            String original = fluidName(editingFluid.selector()) + " · " + editingFluid.amount() + " " + unit;
            text("Original " + (editingFluid.output() ? "output" : "input") + " · " + original,
                    left + 3, top + 5, recipeList.rowWidth() - 6, GRAY);
            boolean invalid = fluidQuantity() <= 0;
            text(invalid ? "Enter a positive amount" : editingFluid.output() ? "Edit fluid output" : "Edit fluid input",
                    sideX, top + 19, sideWidth, invalid ? RED : WHITE);
            text(fluidTarget, sideX, top + 29, sideWidth, AQUA);
            host.drawString(unit, sideX + sideWidth - host.textWidth(unit), top + 44, WHITE, true);
            if (inside(mouseX, mouseY, sideX, top + 19, sideWidth, 2 * LINE)) {
                hoverText = tooltipLines(fluidTarget, fluidTagSummary(fluidTarget, true), "Original " + editingFluid.describe(payload.report().loader(),
                        selectedGrid().recipeType()), "Choose a fluid, then Stage.");
            }
            renderPickerChoices(mouseX, mouseY, fluidTarget);
            return;
        }
        RecipeGridInfo grid = selectedGrid();
        text("Edit slot " + (editingSlot + 1), sideX, top + 19, sideWidth, WHITE);
        List<String> current = grid == null ? List.of() : grid.slots3x3().get(editingSlot);
        String replacement = grid == null ? null : staged.slotReplacement(grid.recipeId(), editingSlot);
        String state = replacement == null ? "Current: " + describe(current) : "Staged: " + replacement;
        text(state, sideX, top + 29, sideWidth, replacement == null ? GRAY : GOLD);
        if (inside(mouseX, mouseY, sideX, top + 29, sideWidth, LINE)) {
            hoverText = tooltipLines(cut(state, sideWidth) ? state : null, replacement == null ? null : "Was: " + describe(current));
        }
        renderPickerChoices(mouseX, mouseY, replacement);
    }

    private void renderPickerChoices(int mouseX, int mouseY, String replacement) {
        pickerList.render(host, mouseX, mouseY, (row, x, y, width, hovered) -> {
            if (row.id().equals(replacement)) outline(x, y, width, ROW, GOLD);
            if (editingFluid != null) drawFluidIcon(row.id(), x + 3, y + 3);
            else drawItem(cycle(List.of(row.id())), x + 3, y + 3);
            String tag = editingFluid == null ? null : fluidTagSummary(row.id(), false);
            String subtitle = tag != null ? tag : row.name().equals(row.id()) ? null : row.id();
            text(row.name(), x + 23, y + (subtitle == null ? 7 : 2), width - 26, WHITE);
            if (subtitle != null) text(subtitle, x + 23, y + 12, width - 26, GRAY);
            if (hovered) {
                hoverId = row.id();
                if (tag != null) {
                    hoverText = tooltipLines(row.id(), fluidTagSummary(row.id(), true));
                } else if (cut(row.name(), width - 26) || cut(row.id(), width - 26)) {
                    hoverText = lines(row.name(), row.name().equals(row.id()) ? null : row.id());
                }
            }
        });
        if (pickerList.rows().isEmpty()) text(editingFluid == null ? "No matching items or tags." : "No matching fluids.",
                sideX + 4, pickerList.y() + 5, sideWidth - 8, GRAY);
    }

    private int previewX() {
        return sideX + (sideWidth - RECIPE_WIDTH) / 2;
    }

    private int previewY() {
        return top + 40;
    }

    private List<SlotBox> inputSlots(RecipeGridInfo grid) {
        int x = previewX();
        int y = previewY();
        if (singleInput(grid)) {
            int slot = 4;
            for (int i = 0; i < 9; i++) {
                if (!grid.slots3x3().get(i).isEmpty()) {
                    slot = i;
                    break;
                }
            }
            return List.of(new SlotBox(slot, x + 21, y + 26));
        }
        var slots = new ArrayList<SlotBox>(9);
        for (int i = 0; i < 9; i++) slots.add(new SlotBox(i, x + 6 + i % 3 * 18, y + 6 + i / 3 * 18));
        return slots;
    }

    private int renderRecipe(String recipe, String result, HardcodedRecipeFinding finding, int mouseX, int mouseY) {
        RecipeGridInfo grid = grids.get(recipe);
        int y = top + 19;
        String name = grid == null ? stackNames(result) : recipeName(recipe);
        if (grid != null && grid.primaryFluid() != null) name = fluidName(shownFluid(grid, grid.primaryFluid()));
        text(name, sideX, y, sideWidth, WHITE);
        String shape = grid == null ? "" : WoodOrigins.path(String.valueOf(grid.recipeType()));
        String kind = shape.isEmpty() ? recipe : titleCase(shape);
        text(grid != null && grid.inferredOutput() ? kind + " · JSON preview" : kind, sideX, y + LINE, sideWidth, GRAY);
        if (inside(mouseX, mouseY, sideX, y, sideWidth, 2 * LINE)) {
            hoverId = recipe;
            hoverText = lines(recipe);
        }
        if (grid == null) {
            return wrapped("No preview is available for this recipe.", sideX, previewY(), sideWidth, bottom, GRAY) + 2;
        }
        boolean editable = tab == Tab.RECIPES;
        int x = previewX();
        y = previewY();
        host.fill(x, y, x + RECIPE_WIDTH, y + RECIPE_HEIGHT, 0xFFC6C6C6);
        bevel(x, y, RECIPE_WIDTH, RECIPE_HEIGHT, 1, WHITE, 0xFF555555);
        for (SlotBox slot : inputSlots(grid)) {
            renderInput(grid, slot, finding, editable, mouseX, mouseY);
        }
        host.drawString("->", x + (singleInput(grid) ? 49 : 62), y + 30, 0xFF505050, false);
        int outX = x + (editable ? 82 : 94);
        int outY = y + 25;
        var primary = grid.primaryFluid();
        if (primary != null) {
            drawFluidSlot(grid, primary, outX, outY, editable, mouseX, mouseY);
            host.drawString("Fluid", outX - 4, outY + 19, 0xFF204866, false);
        } else {
            int count = staged.outputCount(recipe, grid.outputCount());
            drawSlot(outX, outY, count != grid.outputCount());
            String output = itemIcon(grid.outputItemId());
            drawItem(output, outX, outY);
            if (output != null) host.drawString("x" + count, outX, outY + 19, 0xFF303030, false);
            else host.drawString("?", outX + 5, outY + 4, WHITE, true);
            if (inside(mouseX, mouseY, outX - 1, outY - 1, 18, 18)) {
                hoverItem = output;
                hoverText = lines(output == null ? "Dynamic or unknown result" : null,
                        grid.inferredOutput() ? "Result from recipe JSON. Count is read only." : null,
                        count == grid.outputCount() ? null : "Was: x" + grid.outputCount());
            }
        }
        if (staged.isRemoved(recipe)) {
            host.fill(x + 1, y + 1, x + RECIPE_WIDTH - 1, y + RECIPE_HEIGHT - 1, 0xA0000000);
            host.drawString("Disabled", x + (RECIPE_WIDTH - host.textWidth("Disabled")) / 2, y + 28, 0xFFFF5555, true);
        }
        return y + RECIPE_HEIGHT + (editable ? 27 : 5);
    }

    private static boolean singleInput(RecipeGridInfo grid) {
        if (grid.fluids().stream().anyMatch(fluid -> !fluid.output())) return false;
        String type = WoodOrigins.path(String.valueOf(grid.recipeType()));
        return COOKING_TYPES.contains(type) || (!grid.shaped() && !type.startsWith("crafting")
                && grid.slots3x3().stream().filter(slot -> !slot.isEmpty()).count() == 1);
    }

    private void renderInput(RecipeGridInfo grid, SlotBox slot, HardcodedRecipeFinding finding,
                             boolean editable, int mouseX, int mouseY) {
        var fluid = grid.inputFluid(slot.index());
        if (fluid != null) {
            drawFluidSlot(grid, fluid, slot.x(), slot.y(), editable, mouseX, mouseY);
            return;
        }
        List<String> candidates = grid.slots3x3().get(slot.index());
        String exact = staged.slotReplacement(grid.recipeId(), slot.index());
        var shown = new LinkedHashSet<String>();
        var replacements = new LinkedHashSet<String>();
        if (exact != null) {
            shown.add(exact);
            replacements.add(exact);
        } else {
            for (String candidate : candidates) {
                String stagedTarget = staged.replacement(grid.recipeId(), candidate);
                if (stagedTarget != null) {
                    shown.add(stagedTarget);
                    replacements.add(stagedTarget);
                } else if (finding != null && candidate.equals(finding.hardcodedItem())) {
                    String target = "#" + StagedChanges.plainTag(finding.suggestedTag());
                    shown.add(target);
                    replacements.add("Suggested: " + target);
                } else {
                    shown.add(candidate);
                }
            }
        }
        drawSlot(slot.x(), slot.y(), !replacements.isEmpty());
        String icon = cycle(List.copyOf(shown));
        drawItem(icon, slot.x(), slot.y());
        int amount = grid.inputCount(slot.index());
        if (amount > 1) {
            String count = amount <= 99 ? Integer.toString(amount) : "99+";
            host.drawString(count, slot.x() + 16 - host.textWidth(count), slot.y() + 8, WHITE, true);
        }
        if (inside(mouseX, mouseY, slot.x() - 1, slot.y() - 1, 18, 18)) {
            hoverItem = icon;
            var details = new ArrayList<String>();
            if (amount > 1) details.add("Requires " + amount + " items");
            // The item itself is already named above, so only tags and lists add something.
            replacements.stream().filter(value -> !value.equals(icon)).forEach(details::add);
            boolean changed = exact != null || candidates.stream().anyMatch(id -> staged.replacement(grid.recipeId(), id) != null);
            if (changed) details.add("Was: " + describe(candidates));
            else if (replacements.isEmpty() && !candidates.equals(List.of(String.valueOf(icon)))) details.add(describe(candidates));
            if (editable && canEditInputs(grid) && grid.canEditItem(slot.index())) details.add("Click to edit");
            else if (editable && !candidates.isEmpty()) details.add("Read only");
            hoverText = tooltipLines(details.toArray(String[]::new));
        }
    }

    private String fluidAmount(RecipeGridInfo grid, RecipeFluids.Stack fluid) {
        var change = staged.fluidEdit(grid.recipeId(), fluid);
        long amount = change == null ? fluid.amount() : change.amount();
        return amount > 0 ? amount + " " + RecipeFluids.unit(payload.report().loader(), grid.recipeType()) : "";
    }

    private void renderFluids(RecipeGridInfo grid, int mouseX, int mouseY) {
        fluidList.render(host, mouseX, mouseY, (fluid, x, y, width, hovered) -> {
            var change = staged.fluidEdit(grid.recipeId(), fluid);
            String selector = shownFluid(grid, fluid);
            boolean missing = payload.diagnostics().fluids().available() && !payload.diagnostics().fluids().contains(selector);
            String amount = fluidAmount(grid, fluid);
            int right = x + width - 2 - host.textWidth(amount);
            int color = missing ? RED : change != null ? GOLD : canEditFluid(grid, fluid) ? AQUA : GRAY;
            host.drawString(fluid.output() ? "Out" : "In", x + 3, y + 3, WHITE, true);
            text(fluidName(selector), x + 26, y + 3, right - x - 29, color);
            host.drawString(amount, right, y + 3, color, true);
            if (hovered) fluidTooltip(grid, fluid, true);
        });
    }

    private void drawFluidSlot(RecipeGridInfo grid, RecipeFluids.Stack fluid, int x, int y,
                               boolean editable, int mouseX, int mouseY) {
        var change = staged.fluidEdit(grid.recipeId(), fluid);
        drawSlot(x, y, change != null);
        drawFluidIcon(shownFluid(grid, fluid), x, y);
        if (inside(mouseX, mouseY, x - 1, y - 1, 18, 18)) fluidTooltip(grid, fluid, editable);
    }

    /** A droplet remains visible even for a fluid with no bucket item. */
    private void drawFluidIcon(String selector, int x, int y) {
        String icon = itemIcon(payload.diagnostics().fluids().icon(selector));
        drawItem(icon, x, y);
        int size = icon == null ? 2 : 1;
        int center = x + (icon == null ? 8 : 13);
        int base = y + 15;
        int color = selector.endsWith(":lava") ? 0xFFFF913D : 0xFF68E0FF;
        host.fill(center - size, base - 6 * size, center + size, base, color);
        host.fill(center - 2 * size, base - 4 * size, center + 2 * size, base - size, color);
        host.fill(center - size, base - 3 * size, center, base - size, WHITE);
    }

    private void fluidTooltip(RecipeGridInfo grid, RecipeFluids.Stack fluid, boolean editable) {
        var change = staged.fluidEdit(grid.recipeId(), fluid);
        String selector = shownFluid(grid, fluid);
        var catalog = payload.diagnostics().fluids();
        hoverId = selector;
        String amount = fluidAmount(grid, fluid);
        hoverText = tooltipLines((fluid.output() ? "Fluid output" : "Fluid input") + (amount.isEmpty() ? "" : " · " + amount),
                selector, fluidTagSummary(selector, true),
                change == null ? null : "Was " + fluid.describe(payload.report().loader(), grid.recipeType()),
                catalog.available() && !catalog.contains(selector) ? "No registered fluid matches" : null,
                !editable ? null : canEditFluid(grid, fluid) ? "Click to edit fluid or amount" : "Read only");
    }

    private static String describe(List<String> candidates) {
        return candidates.isEmpty() ? "Empty" : some(candidates, 3);
    }

    private void drawSlot(int x, int y, boolean changed) {
        host.fill(x, y, x + 16, y + 16, changed ? 0xFF556947 : 0xFF858585);
        bevel(x - 1, y - 1, 18, 18, 1, changed ? GOLD : 0xFF383838, changed ? GOLD : WHITE);
    }

    private static String itemIcon(String id) {
        return id == null || id.isBlank() || "minecraft:air".equals(id) ? null : id;
    }

    private void drawItem(String id, int x, int y) {
        if (id != null) host.renderItem(id, x, y);
    }

    private String cycle(List<String> ingredients) {
        if (ingredients.isEmpty()) return null;
        if (ingredients.size() == 1 && !ingredients.get(0).startsWith("#")) return itemIcon(ingredients.get(0));
        var options = new LinkedHashSet<String>();
        for (String ingredient : ingredients) {
            if (ingredient.startsWith("#")) options.addAll(tagMembers(ingredient));
            else if (itemIcon(ingredient) != null) options.add(ingredient);
        }
        if (options.isEmpty()) return "minecraft:barrier";
        int index = Math.floorMod(Math.floorDiv(host.nowMillis(), 1200), options.size());
        return new ArrayList<>(options).get(index);
    }

    private List<String> tagMembers(String tag) {
        return tagIcons.computeIfAbsent(StagedChanges.plainTag(tag), id -> {
            var items = new LinkedHashSet<String>();
            collectTagMembers(id, items, new LinkedHashSet<>());
            return List.copyOf(items);
        });
    }

    private void collectTagMembers(String tag, Set<String> items, Set<String> seen) {
        if (!seen.add(tag)) return;
        host.tagItemIds(tag).stream().filter(id -> itemIcon(id) != null).forEach(items::add);
        for (String member : stagedMembers.getOrDefault(tag, List.of())) {
            if (member.startsWith("#")) collectTagMembers(StagedChanges.plainTag(member), items, seen);
            else if (itemIcon(member) != null) items.add(member);
        }
    }

    private void renderConflicts(int mouseX, int mouseY) {
        conflictList.render(host, mouseX, mouseY, (row, x, y, width, hovered) -> {
            if (row.equals(selectedConflict)) {
                outline(x, y, width, ROW, GOLD);
            }
            if (row instanceof ConflictHeader header) {
                var clash = header.clash();
                text(clash.input(), x + 3, y + 2, width - 6, GOLD);
                text(titleCase(WoodOrigins.path(clash.findings().get(0).recipeType())) + ", "
                        + clash.recipes().stream().map(Clashing::result).distinct().count() + " different results", x + 3, y + 12, width - 6, GRAY);
                if (hovered) {
                    if (cut(clash.input(), width - 6)) hoverText = tooltipLines(clash.input());
                }
            } else if (row instanceof CollisionRow collision) {
                boolean removed = staged.isRemoved(collision.recipe());
                checkbox(x + 3, y + 6, removed, true);
                var grid = grids.get(collision.recipe());
                var primary = grid == null ? null : grid.primaryFluid();
                String result = collision.self().result();
                String icon = grid == null ? (result.contains(" ") ? null : itemIcon(result)) : itemIcon(grid.outputItemId());
                if (primary != null) drawFluidIcon(primary.selector(), x + 17, y + 3);
                else drawItem(icon, x + 17, y + 3);
                String name = stackNames(result);
                text(name, x + 37, y + 2, width - 40, removed ? GRAY : WHITE);
                text((removed ? "Disabled: " : "") + collision.recipe(), x + 37, y + 12, width - 40,
                        removed ? RED : GRAY);
                if (hovered) hoverId = collision.recipe();
                if (hovered && mouseX >= x + CHECKBOX_AREA && mouseX < x + 35) {
                    if (primary != null) fluidTooltip(grid, primary, false);
                    else hoverItem = icon;
                } else if (hovered && mouseX < x + CHECKBOX_AREA) {
                    hoverText = lines(removed ? "Enable" : "Disable");
                } else if (hovered && (cut(collision.recipe(), width - 40) || cut(name, width - 40))) {
                    hoverText = tooltipLines(collision.recipe(), result);
                }
            } else if (row instanceof GroupRow group) {
                renderGroupRow(group.group(), x, y, width, hovered, mouseX);
            }
        });
        empty(conflictList, "No recipe conflicts or duplicate items.");
        if (shownConflict() instanceof CollisionRow collision) {
            int y = renderRecipe(collision.recipe(), collision.self().result(), null, mouseX, mouseY);
            if (dropModClashes != null) {
                y += 22;
                if (inside(mouseX, mouseY, sideX, previewY() + RECIPE_HEIGHT + 4, sideWidth, 18)) {
                    String others = rivalMods(collision).stream().map(this::modName).collect(Collectors.joining(" or "));
                    if (!dropRecipes.stream().allMatch(staged::isRemoved)) {
                        hoverText = tooltipLines("Disables recipes that clash with " + others);
                    }
                }
            }
            wrapped(collision.clash().findings().stream()
                    .filter(f -> f.recipeA().equals(collision.recipe()) || f.recipeB().equals(collision.recipe()))
                    .map(RecipeCollisionFinding::reason).distinct().collect(Collectors.joining("\n")), sideX, y, sideWidth, bottom, GRAY);
        } else if (shownConflict() instanceof GroupRow group) {
            renderGroup(group.group(), mouseX, mouseY);
        }
    }

    private void renderGroupRow(DuplicateGroup group, int x, int y, int width, boolean hovered,
                                int mouseX) {
        checkbox(x + 3, y + 6, staged.hasTag(group.suggestedTag(), StagedChanges.itemIds(group)), true);
        int shown = Math.min(group.items().size(), 3);
        for (int index = 0; index < shown; index++) {
            String icon = cycle(List.of(group.items().get(index).id()));
            int iconX = x + 17 + index * 18;
            drawItem(icon, iconX, y + 3);
            if (hovered && mouseX >= iconX && mouseX < iconX + 18) hoverItem = icon;
        }
        int textX = x + 19 + shown * 18;
        String name = groupName(group);
        String shortName = shortTag("#" + StagedChanges.plainTag(group.suggestedTag()));
        boolean sameName = shortName.equalsIgnoreCase("#" + name.replace(' ', '_'));
        text(name + " x" + group.items().size(), textX, y + (sameName ? 7 : 2), x + width - textX - 2, WHITE);
        if (!sameName) text(shortName, textX, y + 12, x + width - textX - 2, AQUA);
        if (hovered && hoverItem == null) {
            String tag = "#" + StagedChanges.plainTag(group.suggestedTag());
            hoverId = tag;
            hoverText = tooltipLines(tag);
        }
    }

    private String groupName(DuplicateGroup group) {
        return group.items().stream().map(DuplicateGroup.Item::id).filter(id -> itemIcon(id) != null)
                .map(this::itemName).findFirst()
                .or(() -> group.items().stream().map(DuplicateGroup.Item::displayName).filter(name -> !name.isBlank()).findFirst())
                .orElseGet(() -> titleCase(group.normalizedName()));
    }

    private void renderGroup(DuplicateGroup group, int mouseX, int mouseY) {
        boolean auInstalled = payload.almostUnified().installed();
        boolean installed = unifiable(group);
        String preferred = installed ? staged.preferredMod(group) : null;
        int y = top + 19;
        wrapped(installed ? "Click the mod whose item recipes should make."
                : auInstalled ? "Almost Unified ignores this tag." : "Added by",
                sideX, y, sideWidth, y + 33, GRAY);
        groupList.render(host, mouseX, mouseY, (item, x, rowY, width, hovered) -> {
            String icon = cycle(List.of(item.id()));
            drawItem(icon, x + 2, rowY + 3);
            if (installed) {
                boolean current = item.modId().equals(preferred);
                host.fill(x + 21, rowY + 2, x + width - 2, rowY + ROW - 2, current ? 0xFF2F5F2F : 0xFF5A5A5A);
                bevel(x + 21, rowY + 2, width - 23, ROW - 4, 1, current ? 0xFF1C1C1C : 0xFF9A9A9A,
                        current ? 0xFF5F9F5F : 0xFF2A2A2A);
                text((current ? "Using " : "Prefer ") + compactMod(item.modId()), x + 25, rowY + 7, width - 30, WHITE);
            } else {
                boolean sameName = itemName(item.id()).equals(groupName(group));
                text(modName(item.modId()), x + 22, rowY + (sameName ? 7 : 2), width - 24, WHITE);
                if (!sameName) text(itemName(item.id()), x + 22, rowY + 12, width - 24, GRAY);
            }
            if (hovered) {
                hoverItem = icon;
                if (installed) hoverText = lines("Applies to every item both mods share");
            }
        });
    }

    /** Almost Unified only unifies material tags, so furniture duplicates like #forge:acacia_chair get no button. */
    private boolean unifiable(DuplicateGroup group) {
        return payload.almostUnified().installed() && AlmostUnifiedConfig.isUnifiableTag(group.suggestedTag());
    }

    /** Drops common decor prefixes and separators so the mod name fits the button. */
    private static String compactMod(String modId) {
        String name = modId.startsWith("mcw") && modId.length() > 3 ? modId.substring(3) : modId;
        return name.replace('_', ' ');
    }

    private void renderWood(int mouseX, int mouseY) {
        woodList.render(host, mouseX, mouseY, (wood, x, y, width, hovered) ->
                renderWoodRow(wood, x, y, width, hovered, mouseX));
        empty(woodList, "No modded woods found.");
        renderEntries(mouseX, mouseY);
    }

    private void renderWoodRow(WoodMatrix.WoodSet wood, int x, int y, int width, boolean hovered,
                               int mouseX) {
        if (wood.woodId().equals(selectedWood)) {
            host.fill(x, y, x + width, y + 18, 0x30FFFFFF);
        }
        String mod = namespace(wood.woodId());
        String name = WoodOrigins.path(wood.woodId());
        boolean toggle = payload.everyCompat().installed();
        boolean enabled = !toggle || staged.woodEnabled(mod, name);
        if (toggle) {
            checkbox(x + 3, y + 4, enabled, pending == null);
        }
        int iconX = x + (payload.everyCompat().installed() ? 17 : 3);
        String icon = itemIcon(wood.plankId());
        drawItem(icon, iconX, y + 1);

        WoodMatrix matrix = payload.report().woodMatrix();
        Map<String, Integer> coverage = matrix.coverage().getOrDefault(wood.woodId(), Map.of());
        int total = matrix.decorMods().size();
        long covered = matrix.decorMods().stream().filter(decor -> coverage.getOrDefault(decor.modId(), 0) > 0).count();
        String count = total == 0 ? "" : covered + "/" + total;
        int countX = x + width - 4 - host.textWidth(count);
        host.drawString(count, countX, y + 5, covered < total ? AMBER : GRAY, true);
        long sameName = matrix.woodSets().stream().filter(other -> other.name().equals(wood.name())).count();
        String label = sameName > 1 && !mod.isEmpty() ? wood.name() + " (" + mod + ")" : wood.name();
        text(label, iconX + 20, y + 5, countX - iconX - 26, enabled ? WHITE : GRAY);
        if (hovered) {
            if (mouseX >= iconX && mouseX < iconX + 16) hoverItem = icon;
            hoverId = wood.woodId();
            // Name whichever mods make the shorter list.
            boolean listCovered = covered > 0 && covered < total - covered;
            hoverText = toggle && mouseX < x + CHECKBOX_AREA ? lines((enabled ? "Disable" : "Enable") + " in Every Compat")
                    : tooltipLines(cut(label, countX - iconX - 26) ? label : null,
                            coverageLine(listCovered ? "Covered: " : "Missing: ", matrix, coverage, listCovered));
        }
    }

    /** Returns null when no mod is in the wanted state. */
    private static String coverageLine(String label, WoodMatrix matrix, Map<String, Integer> coverage, boolean covered) {
        var mods = matrix.decorMods().stream()
                .filter(decor -> (coverage.getOrDefault(decor.modId(), 0) > 0) == covered)
                .map(WoodMatrix.DecorMod::name).toList();
        return mods.isEmpty() ? null : label + some(mods, 8);
    }

    private void renderEntries(int mouseX, int mouseY) {
        boolean installed = payload.everyCompat().installed();
        Widget save = serverButtons.get(ActionType.SAVE_COMPANION_CONFIG);
        int headingWidth = save == null ? sideWidth : sideWidth - 78;
        text("Every Compat", sideX, top + 4, headingWidth, WHITE);
        if (save != null && save.hovered(mouseX, mouseY)) {
            hoverText = tooltipLines(host.isLocalServer() ? null : DEDICATED_WARNING);
        }
        if (staged.disablesEveryCompat()) {
            wrapped(EC_DISABLE_WARNING, sideX, top + 19, sideWidth, entryList.y(), AMBER);
        }
        entryList.render(host, mouseX, mouseY, (row, x, y, width, hovered) -> {
            boolean header = row.name() == null;
            boolean enabled = entryEnabled(row);
            int indent = header ? 3 : 13;
            checkbox(x + indent, y + 2, enabled, pending == null);
            text(row.label(), x + indent + 14, y + 3, width - indent - 16, header || enabled ? WHITE : GRAY);
            if (hovered) {
                hoverText = cut(row.label(), width - indent - 16) ? lines(row.label()) : List.of();
            }
        });
        if (entryList.rows().isEmpty()) {
            wrapped(!installed ? "Not installed."
                            : !payload.everyCompat().fileExists()
                            ? "Start the game once with Every Compat to create its config."
                            : "Every Compat lists no blocks.", sideX + 6, entryList.y() + 6, sideWidth - 12, bottom, GRAY);
        }
    }

    private void renderDraft(int mouseX, int mouseY) {
        if (reviewing) renderReview(mouseX, mouseY);
        else renderStaged(mouseX, mouseY);
        renderDraftSettings(mouseX, mouseY);
    }

    private void renderReview(int mouseX, int mouseY) {
        int x = left + 56;
        int available = mainWidth() - 56;
        int count = review.directRecipes() + review.tagRecipes();
        String total = count + (count == 1 ? " recipe" : " recipes");
        // After applying there is nothing left to count, but a pending change that reaches no recipe is worth showing.
        boolean counted = count > 0 || !reviewList.rows().isEmpty();
        if (counted) text(total, x, top, available, WHITE);
        String split = review.tagRecipes() == 0 ? "" : review.directRecipes() == 0 ? "via tags"
                : review.directRecipes() + " direct, " + review.tagRecipes() + " via tags";
        if (!split.isEmpty()) text(split, x, top + LINE, available, AQUA);
        if (counted && inside(mouseX, mouseY, x, top, available, 2 * LINE)) {
            hoverText = lines("Estimate. Hidden inputs are not counted.");
        }
        reviewList.render(host, mouseX, mouseY, (change, rowX, y, width, hovered) -> {
            int textX = rowX + 4;
            if (change.icon() != null) {
                drawItem(cycle(List.of(change.icon())), rowX + 2, y + 3);
                textX = rowX + 22;
            }
            int textWidth = rowX + width - 4 - textX;
            text(change.title(), textX, y + 2, textWidth, WHITE);
            int beforeWidth = Math.min(host.textWidth(change.before()),
                    Math.max(textWidth / 2, textWidth - host.textWidth(change.after())));
            text(change.before(), textX, y + 12, beforeWidth, GRAY);
            text(change.after(), textX + beforeWidth, y + 12, textWidth - beforeWidth, GREEN);
            if (hovered && !change.details().isEmpty()) {
                // Removals come first. Keep room for both kinds when the list is cut.
                int removed = (int) change.details().stream().filter(line -> line.startsWith("- ")).count();
                var added = change.details().stream().filter(line -> !line.startsWith("- ")).toList();
                int showRemoved = Math.min(removed, Math.max(DETAIL_LINES / 2, DETAIL_LINES - added.size()));
                int showAdded = Math.min(added.size(), DETAIL_LINES - showRemoved);
                boolean titled = !added.isEmpty() && !added.get(0).startsWith("+ ");
                var details = new ArrayList<String>();
                if (titled) details.add(added.get(0));
                change.details().stream().filter(line -> line.startsWith("- ")).limit(showRemoved).forEach(details::add);
                details.addAll(added.subList(titled ? 1 : 0, showAdded));
                int hidden = change.details().size() - showRemoved - showAdded;
                if (hidden > 0) details.add("+" + hidden + " more");
                hoverText = tooltipLines(details.toArray(String[]::new));
            } else if (hovered && (cut(change.title(), textWidth) || cut(change.before(), beforeWidth)
                    || cut(change.after(), textWidth - beforeWidth))) {
                hoverText = tooltipLines(change.title(), change.before() + change.after());
            }
        });
        empty(reviewList, "No changes since apply.");
    }

    private void renderStaged(int mouseX, int mouseY) {
        text("Staged (" + stagedTotal + ")", left + 56, top, mainWidth() - 56, WHITE);
        stagedList.render(host, mouseX, mouseY, (entry, x, y, width, hovered) -> {
            host.drawString("x", x + 4, y + 4, hovered && mouseX < x + REMOVE_AREA ? RED : GRAY, true);
            int textX = x + REMOVE_AREA;
            if (entry.icon() != null) {
                drawItem(cycle(List.of(entry.icon())), textX, y + 1);
                textX += 19;
            }
            var fluid = entry.fluid();
            String shown = fluid != null ? (fluid.output() ? "Out" : "In") + " " + fluid.amount() + " "
                    + RecipeFluids.editUnit(payload.report().loader()) + " " + fluidName(fluid.to()) + " · " + recipeName(entry.recipe())
                    : entry.recipe() == null && !entry.text().contains("#") && !entry.text().startsWith("Convert ") ? entry.text()
                    : entry.text().startsWith("Disable ") ? "Disable " + recipeName(entry.recipe())
                    : readable(entry.text(), entry.recipe());
            text(shown, textX, y + 5, x + width - textX - 2, WHITE);
            if (hovered && (!shown.equals(entry.text()) || cut(shown, x + width - textX - 2))) hoverText = tooltipLines(entry.text());
        });
        empty(stagedList, "Nothing is staged.");
    }

    private void renderDraftSettings(int mouseX, int mouseY) {
        if (formatButton != null) {
            if (!payload.kubeJsInstalled() && formatButton.hovered(mouseX, mouseY)) {
                hoverText = lines("Needs KubeJS");
            }
            String target = staged.format().equals("kubejs") ? "To: kubejs/" : "To: " + payload.targetDescription();
            int targetY = formatButton.y() + 20;
            text(target, sideX, targetY, sideWidth, GRAY);
            if (inside(mouseX, mouseY, sideX, targetY, sideWidth, LINE)) {
                hoverText = tooltipLines(cut(target, sideWidth) ? target : null, "Change with /mp target");
            }
        }
        Widget lastButton = serverButtons.getOrDefault(ActionType.UNDO_COMPANION_CONFIG,
                serverButtons.get(ActionType.RESET));
        int y = lastButton.y() + 24;
        for (String warning : companionWarnings()) {
            if (y + LINE > bottom) break;
            int warningTop = y;
            y = wrapped(warning, sideX, y, sideWidth, bottom, AMBER) + 2;
            if (inside(mouseX, mouseY, sideX, warningTop, sideWidth, y - warningTop)) {
                hoverText = lines(warning);
            }
        }
        List<String> warnings = payload.report().warnings();
        if (!warnings.isEmpty() && y + LINE <= bottom) {
            text(warnings.size() + " scan warnings", sideX, y, sideWidth, AMBER);
            if (inside(mouseX, mouseY, sideX, y, sideWidth, LINE)) {
                hoverText = lines(warnings.stream().limit(8).toArray(String[]::new));
            }
        }
    }

    /** Every Compat disables hide blocks from tabs and recipes, and a dedicated server's config/ must reach every client. */
    private List<String> companionWarnings() {
        var result = new ArrayList<String>();
        if (staged.disablesEveryCompat()) {
            result.add(EC_DISABLE_WARNING);
        }
        if (staged.everyCompatCount() + staged.almostUnifiedCount() > 0) {
            result.add(host.isLocalServer() ? "Companion config changes require a restart." : DEDICATED_WARNING);
        }
        return result;
    }

    /** The only place for server answers, the restart reminder and the staged count. */
    private void renderStatus(int mouseX, int mouseY) {
        String status = message;
        int color = messageColor;
        boolean remind = restartRequired && !message.toLowerCase(Locale.ROOT).contains("restart");
        if (message.isEmpty()) {
            String count = stagedTotal == 0 && !dirty ? "" : stagedTotal + " staged" + (dirty ? ", not saved" : "");
            status = remind ? "Restart required. " + count : count;
            color = remind ? AMBER : GRAY;
        } else if (remind && messageColor == GREEN) {
            status = "Restart required. " + message;
            color = AMBER;
        }
        int y = panelY + panelHeight - 17;
        int height = LINE;
        List<String> lines = wrap(status, bottomTextWidth);
        if (lines.size() <= 1) {
            text(status, left, y, bottomTextWidth, color);
        } else {
            // Server answers such as "Applied ... Confirmed 1/1 rewrites." must stay readable at small GUI sizes.
            y = panelY + panelHeight - 22;
            height = 2 * LINE;
            host.drawString(lines.get(0), left, y, color, true);
            text(String.join(" ", lines.subList(1, lines.size())), left, y + LINE, bottomTextWidth, color);
        }
        if (!status.isBlank() && inside(mouseX, mouseY, left, y, bottomTextWidth, height)) {
            hoverText = tooltipLines(status);
        }
    }
}
