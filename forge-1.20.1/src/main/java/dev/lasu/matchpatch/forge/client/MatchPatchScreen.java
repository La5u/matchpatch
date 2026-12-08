package dev.lasu.matchpatch.forge.client;

import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.DuplicateGroup;
import dev.lasu.matchpatch.core.analyze.HardcodedRecipeFinding;
import dev.lasu.matchpatch.core.analyze.RecipeCollisionFinding;
import dev.lasu.matchpatch.core.analyze.WoodMatrix;
import dev.lasu.matchpatch.core.config.AlmostUnifiedConfig;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.RecipeGridInfo;
import dev.lasu.matchpatch.forge.ForgeNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class MatchPatchScreen extends Screen {
    private static final ResourceLocation STONE = new ResourceLocation("textures/block/deepslate.png");
    private static final ResourceLocation CRAFTING = new ResourceLocation("textures/gui/container/crafting_table.png");
    private static final int ROW = 22;
    private static final int LINE = 10;
    private static final int CHECKBOX_AREA = 15;
    private static final int RECIPE_WIDTH = 126;
    private static final int RECIPE_HEIGHT = 64;
    private static final int WOOD_LABEL = 112;
    private static final int WOOD_CELL = 24;
    private static final int WOOD_HEADER = 28;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFFA8A8A8;
    private static final int GREEN = 0xFF55FF55;
    private static final int RED = 0xFFFF6B6B;
    private static final int GOLD = 0xFFFFAA00;
    private static final int AQUA = 0xFF7FD4FF;
    private static final int NATIVE = 0xFF3C7D3C;
    private static final int GENERATED = 0xFF3A62A8;
    private static final int MISSING = 0xFF7D3030;

    private static final String EC_DISABLE_WARNING = "Disabled EC entries hide from tabs & recipes on restart";
    private static final String DEDICATED_WARNING =
            "Dedicated server: copy config/ changes to clients before restarting or clients will be kicked.";
    private static final Set<String> COOKING_TYPES =
            Set.of("smelting", "smoking", "blasting", "campfire_cooking");

    private enum Tab { ITEMS, RECIPES, CONFLICTS, WOOD, DRAFT }

    /** An untagged item or a broken tag. The values are empty when there is no known fix. */
    private record TagRow(String icon, String title, String reason, String tag, List<String> values) {}

    private sealed interface ConflictRow permits ConflictHeader, CollisionRow, GroupRow {}

    private record ConflictHeader(RecipeCollisionFinding finding) implements ConflictRow {}

    private record CollisionRow(RecipeCollisionFinding finding, String recipe, String other, String result,
                                String mod) implements ConflictRow {}

    private record GroupRow(DuplicateGroup group) implements ConflictRow {}

    /** A null name toggles every entry of the mod. */
    private record EntryRow(String mod, String name) {}

    private final StagedChanges staged = new StagedChanges();
    private final Map<Tab, String> searches = new EnumMap<>(Tab.class);
    private final Map<String, RecipeGridInfo> grids = new HashMap<>();
    private final ScrollList<TagRow> itemList = new ScrollList<>(ROW);
    private final ScrollList<HardcodedRecipeFinding> recipeList = new ScrollList<>(ROW);
    private final ScrollList<ConflictRow> conflictList = new ScrollList<>(ROW);
    private final ScrollList<DuplicateGroup.Item> groupList = new ScrollList<>(ROW);
    private final ScrollList<WoodMatrix.WoodSet> woodList = new ScrollList<>(18);
    private final ScrollList<EntryRow> entryList = new ScrollList<>(14);
    private final ScrollList<StagedChanges.Entry> stagedList = new ScrollList<>(18);

    private OpenUiPayload payload;
    private ItemLookup items;
    private WoodOrigins woodOrigins;
    private Tab tab = Tab.ITEMS;
    private HardcodedRecipeFinding selectedRecipe;
    private ConflictRow selectedConflict;
    private String selectedDecor;
    private int woodColumn;
    private String projectName = "";
    private ActionType pending;
    private boolean dirty;
    private boolean closeWarned;
    private boolean resetArmed;
    private boolean restartRequired;
    private String message = "";
    private int messageColor = GRAY;
    private int stagedTotal;
    private List<String> stagedCounts = List.of();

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
    private int messageY;
    private int bottomTextWidth;
    private EditBox search;
    private EditBox project;
    private final List<Button> serverButtons = new ArrayList<>();
    private final Map<Tab, Button> tabButtons = new EnumMap<>(Tab.class);
    private Button selectAll;
    private Button formatButton;
    private Button resetButton;

    private ItemStack hoverStack = ItemStack.EMPTY;
    private List<Component> hoverText = List.of();

    public MatchPatchScreen(OpenUiPayload payload) {
        super(Component.literal("Match & Patch"));
        use(payload);
        staged.load(payload);
    }

    private void use(OpenUiPayload next) {
        payload = next;
        items = new ItemLookup(next.report());
        woodOrigins = null;
        grids.clear();
        next.recipeGrids().forEach(grid -> grids.put(grid.recipeId(), grid));
        selectedRecipe = null;
        selectedConflict = null;
    }

    void onResponse(ActionResponse response) {
        ActionType action = pending;
        pending = null;
        if (response.ok() && (action == ActionType.UNDO || action == ActionType.RESET)) {
            // The server compares the companion configs with the ones this game loaded.
            restartRequired = response.restartRequired();
        } else {
            restartRequired |= response.restartRequired();
        }
        say(response.message(), response.ok() ? GREEN : RED);
        if (response.refreshedPayload() != null) {
            use(response.refreshedPayload());
            if (action == ActionType.SAVE_COMPANION_CONFIG) {
                staged.companionsSaved(payload);
            } else {
                staged.load(payload);
                dirty = !response.ok();
            }
        } else if (response.ok() && action == ActionType.SAVE_DRAFT) {
            dirty = false;
        }
        changed();
        rebuildWidgets();
    }

    private void say(String text, int color) {
        message = text == null ? "" : text;
        messageColor = color;
    }

    private void send(ActionType type) {
        if (pending != null) {
            return;
        }
        try {
            ClientPacketHandler.expect(this);
            ForgeNetwork.sendAction(staged.request(type, projectName));
            pending = type;
            say(switch (type) {
                case APPLY, UNDO, RESET -> "Reloading Minecraft data...";
                default -> "Waiting for the server...";
            }, GRAY);
        } catch (IllegalArgumentException e) {
            ClientPacketHandler.expect(null);
            say(e.getMessage(), RED);
        }
        updateButtons();
    }

    /** Edits wait for the server's answer because it can replace everything that is staged. */
    private void edit(Runnable change) {
        if (pending != null) {
            return;
        }
        change.run();
        dirty = true;
        closeWarned = false;
        changed();
        updateButtons();
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1));
    }

    private void changed() {
        stagedTotal = staged.total();
        stagedCounts = new ArrayList<>(List.of("Tag additions: " + staged.tagCount(), "Recipe rewrites: " + staged.rewriteCount(),
                "Recipe removals: " + staged.removalCount(), "Every Compat toggles: " + staged.everyCompatCount(),
                "Almost Unified changes: " + staged.almostUnifiedCount()));
        if (staged.conversionCount() > 0) {
            stagedCounts.add("Conversions: " + staged.conversionCount());
        }
        stagedList.rows(staged.entries());
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 8, 760);
        panelHeight = Math.min(height - 8, 460);
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;
        left = panelX + 6;
        top = panelY + 26;
        contentWidth = panelWidth - 12;
        bottom = panelY + panelHeight - 26;
        sideWidth = Mth.clamp(contentWidth * 2 / 5, RECIPE_WIDTH + 4, tab == Tab.DRAFT ? 230 : 190);
        sideX = left + contentWidth - sideWidth;
        serverButtons.clear();
        tabButtons.clear();
        search = null;
        project = null;
        selectAll = null;
        formatButton = null;
        resetButton = null;
        resetArmed = false;

        int tabWidth = contentWidth / Tab.values().length;
        for (Tab value : Tab.values()) {
            tabButtons.put(value, button(Component.empty(), left + value.ordinal() * tabWidth, panelY + 5, tabWidth - 2, () -> {
                tab = value;
                rebuildWidgets();
            }));
        }
        if (tab == Tab.DRAFT) {
            initDraft();
        } else {
            initSearch();
        }
        layoutLists();

        int y = panelY + panelHeight - 22;
        int x = left + contentWidth;
        x -= 42;
        button(Component.literal("Close"), x, y, 42, this::onClose);
        x -= 42;
        serverButtons.add(button(Component.literal("Undo"), x, y, 40, () -> send(ActionType.UNDO)));
        x -= 44;
        serverButtons.add(button(Component.literal("Apply"), x, y, 42, () -> send(ActionType.APPLY)));
        x -= 64;
        serverButtons.add(button(Component.literal("Save Draft"), x, y, 62, () -> send(ActionType.SAVE_DRAFT)));
        bottomTextWidth = x - left - 4;
        changed();
        filter();
        updateButtons();
    }

    private Button button(Component text, int x, int y, int width, Runnable action) {
        return addRenderableWidget(Button.builder(text, pressed -> action.run()).bounds(x, y, width, 18).build());
    }

    private void initSearch() {
        int searchWidth = tab == Tab.WOOD ? WOOD_LABEL : Math.min(220, contentWidth - 90);
        search = new EditBox(font, left + 1, top + 1, searchWidth - 2, 14, Component.literal("Search"));
        search.setMaxLength(100);
        search.setValue(searches.getOrDefault(tab, ""));
        search.setHint(Component.literal("Search...").withStyle(ChatFormatting.DARK_GRAY));
        search.setResponder(text -> {
            searches.put(tab, text);
            activeLists().get(0).scrollTo(0);
            filter();
            updateButtons();
        });
        addRenderableWidget(search);
        if (tab == Tab.ITEMS || tab == Tab.RECIPES) {
            selectAll = button(Component.empty(), left + searchWidth + 4, top - 1, 84, this::toggleAll);
        } else if (tab == Tab.WOOD) {
            Button save = button(Component.literal("Save config"), left + contentWidth - 70, top - 1, 70,
                    () -> send(ActionType.SAVE_COMPANION_CONFIG));
            save.setTooltip(Tooltip.create(Component.literal(
                    "Writes only the staged Every Compat and Almost Unified settings. Apply also saves them.")));
            serverButtons.add(save);
            button(Component.literal("<"), left + WOOD_LABEL - 38, top + 24, 17, () -> scrollWood(-1));
            button(Component.literal(">"), left + WOOD_LABEL - 20, top + 24, 17, () -> scrollWood(1));
        }
    }

    private void initDraft() {
        int y = top + stagedCounts().size() * LINE + 2;
        int half = sideWidth / 2;
        formatButton = button(Component.empty(), sideX, y, sideWidth, () -> edit(staged::toggleFormat));
        y += 31;
        project = new EditBox(font, sideX + 1, y + 1, sideWidth - 2, 14, Component.literal("Project name"));
        project.setMaxLength(64);
        project.setFilter(text -> text.matches("[a-zA-Z0-9_-]*"));
        project.setHint(Component.literal("Project name").withStyle(ChatFormatting.DARK_GRAY));
        project.setValue(projectName);
        project.setResponder(text -> {
            projectName = text;
            updateButtons();
        });
        addRenderableWidget(project);
        y += 18;
        serverButtons.add(button(Component.literal("Export Project"), sideX, y, half - 1, () -> send(ActionType.EXPORT_PROJECT)));
        serverButtons.add(button(Component.literal("Import Project"), sideX + half, y, sideWidth - half,
                () -> send(ActionType.IMPORT_PROJECT)));
        y += 19;
        // Save Draft and Undo live in the bottom bar.
        serverButtons.add(button(Component.literal("Clear Draft"), sideX, y, sideWidth, () -> send(ActionType.CLEAR_DRAFT)));
        y += 19;
        int resetWidth = Math.max(52, sideWidth / 3);
        int applyWidth = sideWidth - resetWidth;
        serverButtons.add(button(Component.literal("Apply & Reload"), sideX, y, applyWidth - 1, () -> send(ActionType.APPLY)));
        resetButton = button(Component.empty(), sideX + applyWidth, y, resetWidth, () -> {
            if (resetArmed) {
                resetArmed = false;
                send(ActionType.RESET);
            } else {
                resetArmed = true;
                say("Press Sure? to remove every applied fix and the undo history.", GOLD);
                updateButtons();
            }
        });
        serverButtons.add(resetButton);
        messageY = y + 21;
    }

    private List<String> stagedCounts() {
        if (stagedCounts.isEmpty()) changed();
        return stagedCounts;
    }

    private void layoutLists() {
        int listTop = top + 19;
        int listHeight = bottom - listTop;
        int mainWidth = contentWidth - sideWidth - 4;
        itemList.bounds(left, listTop, contentWidth, listHeight);
        recipeList.bounds(left, listTop, mainWidth, listHeight);
        conflictList.bounds(left, listTop, mainWidth, listHeight);
        groupList.bounds(sideX, listTop + 34, sideWidth, listHeight - 34);
        int entriesWidth = Mth.clamp(contentWidth / 4, 100, 170);
        int woodTop = top + 44;
        woodList.bounds(left, woodTop, contentWidth - entriesWidth - 4, bottom - woodTop);
        entryList.bounds(left + contentWidth - entriesWidth, woodTop, entriesWidth, bottom - woodTop);
        stagedList.bounds(left, top + 12, mainWidth, bottom - top - 12);
        scrollWood(0);
    }

    private List<ScrollList<?>> activeLists() {
        return switch (tab) {
            case ITEMS -> List.of(itemList);
            case RECIPES -> List.of(recipeList);
            case CONFLICTS -> selectedConflict instanceof GroupRow ? List.of(conflictList, groupList) : List.of(conflictList);
            case WOOD -> List.of(woodList, entryList);
            case DRAFT -> List.of(stagedList);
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
                    rows.add(new TagRow(finding.itemId(), items.name(finding.itemId()), finding.reason(),
                            StagedChanges.plainTag(finding.suggestedTag()), List.of(finding.itemId())));
                }
                for (var finding : report.brokenTags()) {
                    String bridge = finding.suggestedBridgeTag();
                    rows.add(new TagRow(bridge, "#" + StagedChanges.plainTag(finding.tag()),
                            finding.reason() + " Used by " + finding.recipeCount() + " recipes.",
                            StagedChanges.plainTag(finding.tag()), bridge == null ? List.of() : List.of(bridge)));
                }
                rows.removeIf(row -> !matches(row.title(), row.icon(), row.tag()));
                itemList.rows(rows);
            }
            case RECIPES -> {
                recipeList.rows(report.hardcodedRecipes().stream().filter(finding -> matches(finding.recipeId(),
                        finding.hardcodedItem(), finding.suggestedTag(), items.name(finding.resultItem()),
                        items.name(finding.hardcodedItem()))).toList());
                if (!recipeList.rows().contains(selectedRecipe)) {
                    selectedRecipe = recipeList.rows().isEmpty() ? null : recipeList.rows().get(0);
                }
            }
            case CONFLICTS -> {
                var rows = new ArrayList<ConflictRow>();
                for (var finding : report.recipeCollisions()) {
                    if (matches(finding.recipeA(), finding.recipeB(), items.name(finding.resultA()),
                            items.name(finding.resultB()), finding.conflictingInput())) {
                        rows.add(new ConflictHeader(finding));
                        rows.add(new CollisionRow(finding, finding.recipeA(), finding.recipeB(), finding.resultA(), finding.modA()));
                        rows.add(new CollisionRow(finding, finding.recipeB(), finding.recipeA(), finding.resultB(), finding.modB()));
                    }
                }
                for (var group : report.duplicateGroups()) {
                    if (matches(group.normalizedName(), group.suggestedTag())
                            || group.items().stream().anyMatch(item -> matches(item.id(), item.displayName()))) {
                        rows.add(new GroupRow(group));
                    }
                }
                conflictList.rows(rows);
                if (!rows.contains(selectedConflict)) {
                    select(rows.stream().filter(row -> !(row instanceof ConflictHeader)).findFirst().orElse(null));
                }
            }
            case WOOD -> {
                woodList.rows(report.woodMatrix().woodSets().stream()
                        .filter(wood -> matches(wood.name(), wood.woodId())).toList());
                filterEntries();
            }
            case DRAFT -> { }
        }
    }

    private void select(ConflictRow row) {
        selectedConflict = row;
        if (row instanceof GroupRow group) {
            groupList.rows(group.group().items());
            groupList.scrollTo(0);
        }
    }

    private void filterEntries() {
        var rows = new ArrayList<EntryRow>();
        payload.everyCompat().entries().forEach((mod, names) -> {
            if (selectedDecor == null || selectedDecor.equals(WoodOrigins.decorMod(mod))) {
                rows.add(new EntryRow(mod, null));
                names.keySet().forEach(name -> rows.add(new EntryRow(mod, name)));
            }
        });
        entryList.rows(rows);
    }

    private int woodColumns() {
        return Math.max(1, (woodList.rowWidth() - WOOD_LABEL) / WOOD_CELL);
    }

    private void scrollWood(int delta) {
        int count = payload.report().woodMatrix().decorMods().size();
        woodColumn = Mth.clamp(woodColumn + delta, 0, Math.max(0, count - woodColumns()));
    }

    private boolean fixable(TagRow row) {
        return !row.values().isEmpty();
    }

    private boolean fixable(HardcodedRecipeFinding finding) {
        return finding.rewritable();
    }

    private boolean allSelected() {
        return tab == Tab.ITEMS
                ? itemList.rows().stream().filter(this::fixable).allMatch(row -> staged.hasTag(row.tag(), row.values()))
                : recipeList.rows().stream().filter(this::fixable).allMatch(staged::hasRewrite);
    }

    private void toggleAll() {
        boolean add = !allSelected();
        edit(() -> {
            if (tab == Tab.ITEMS) {
                itemList.rows().stream().filter(this::fixable).forEach(row -> staged.setTag(row.tag(), row.values(), add));
            } else {
                recipeList.rows().stream().filter(this::fixable).forEach(finding -> staged.setRewrite(finding, add));
            }
        });
    }

    private void updateButtons() {
        AuditReport report = payload.report();
        var summary = report.summary();
        tabButtons.forEach((value, button) -> {
            String text = switch (value) {
                case ITEMS -> "Items " + (report.untaggedLookalikes().size() + report.brokenTags().size());
                case RECIPES -> "Recipes " + report.hardcodedRecipes().size();
                case CONFLICTS -> "Conflicts " + (report.recipeCollisions().size() + report.duplicateGroups().size());
                case WOOD -> "Wood " + summary.woodGapCount();
                case DRAFT -> "Draft " + stagedTotal;
            };
            button.setMessage(Component.literal(fit(text, button.getWidth() - 4))
                    .withStyle(value == tab ? ChatFormatting.YELLOW : ChatFormatting.WHITE));
        });
        boolean hasPlan = payload.applyState().plan() != null;
        for (Button button : serverButtons) {
            button.active = pending == null && switch (button.getMessage().getString()) {
                case "Undo" -> payload.applyState().canUndo();
                case "Apply", "Apply & Reload" -> stagedTotal > 0 || hasPlan;
                case "Export Project", "Import Project" -> !projectName.isEmpty();
                case "Save config" -> staged.everyCompatCount() + staged.almostUnifiedCount() > 0;
                case "Clear Draft" -> dirty || payload.draft() != null || stagedTotal > 0;
                default -> true;
            };
        }
        if (resetButton != null) {
            resetButton.setMessage(Component.literal(resetArmed ? "Sure?" : "Reset All"));
            resetButton.active = pending == null && (hasPlan || payload.applyState().canUndo());
        }
        if (selectAll != null) {
            boolean any = tab == Tab.ITEMS ? itemList.rows().stream().anyMatch(this::fixable)
                    : recipeList.rows().stream().anyMatch(this::fixable);
            selectAll.active = any && pending == null;
            selectAll.setMessage(Component.literal(any && allSelected() ? "Clear shown" : "Select shown"));
        }
        if (formatButton != null) {
            boolean kubeJs = staged.format().equals("kubejs");
            formatButton.setMessage(Component.literal("Format: " + (kubeJs ? "KubeJS" : "Datapack")));
            // A draft from another pack can need KubeJS, so leave a way back to Datapack.
            formatButton.active = pending == null && (payload.kubeJsInstalled() || kubeJs);
            formatButton.setTooltip(payload.kubeJsInstalled() ? null
                    : Tooltip.create(Component.literal("Install KubeJS to use its format.")));
        }
    }

    @Override
    public void tick() {
        if (search != null) search.tick();
        if (project != null) project.tick();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        if (dirty && pending == null && !closeWarned) {
            closeWarned = true;
            say("Unsaved changes. Close again to discard them, or use Save Draft.", GOLD);
            return;
        }
        super.onClose();
    }

    // Input

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        setFocused(null);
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
                if (row != null && fixable(row)) {
                    edit(() -> staged.setTag(row.tag(), row.values(), !staged.hasTag(row.tag(), row.values())));
                }
            }
            case RECIPES -> {
                var finding = recipeList.rowAt(mouseX, mouseY);
                if (finding != null) {
                    selectedRecipe = finding;
                    if (mouseX < left + CHECKBOX_AREA && fixable(finding)) {
                        edit(() -> staged.setRewrite(finding, !staged.hasRewrite(finding)));
                    }
                }
            }
            case CONFLICTS -> clickConflicts(mouseX, mouseY);
            case WOOD -> clickWood(mouseX, mouseY);
            case DRAFT -> {
                var entry = stagedList.rowAt(mouseX, mouseY);
                if (entry != null) {
                    edit(entry.remove());
                }
            }
        }
        return true;
    }

    private void clickConflicts(double mouseX, double mouseY) {
        ConflictRow row = conflictList.rowAt(mouseX, mouseY);
        if (row != null && !(row instanceof ConflictHeader)) {
            select(row);
            if (mouseX < left + CHECKBOX_AREA) {
                if (row instanceof CollisionRow collision) {
                    edit(() -> {
                        boolean disable = !staged.isRemoved(collision.recipe());
                        staged.setRemoved(collision.recipe(), disable);
                        // Keep one recipe of the pair.
                        if (disable) staged.setRemoved(collision.other(), false);
                    });
                } else if (row instanceof GroupRow group) {
                    List<String> ids = StagedChanges.itemIds(group.group());
                    String tag = group.group().suggestedTag();
                    edit(() -> staged.setTag(tag, ids, !staged.hasTag(tag, ids)));
                }
            }
            return;
        }
        if (selectedConflict instanceof GroupRow group && unifiable(group.group())) {
            var item = groupList.rowAt(mouseX, mouseY);
            if (item != null && !item.modId().equals(staged.preferredMod(group.group()))) {
                edit(() -> {
                    if (!staged.prefer(group.group(), item.modId())) {
                        say("minecraft always stays first in Almost Unified, so the vanilla item still wins here.", GOLD);
                    }
                });
            }
        }
    }

    private void clickWood(double mouseX, double mouseY) {
        var wood = woodList.rowAt(mouseX, mouseY);
        if (wood != null && canToggle(wood)) {
            String mod = namespace(wood.woodId());
            String name = WoodOrigins.path(wood.woodId());
            edit(() -> staged.setWood(mod, name, !staged.woodEnabled(mod, name)));
            return;
        }
        var decor = decorAt(mouseX, mouseY);
        if (decor != null) {
            selectedDecor = decor.modId().equals(selectedDecor) ? null : decor.modId();
            entryList.scrollTo(0);
            filterEntries();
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

    /** Every Compat has no switch for vanilla wood because decor mods already support it. */
    private boolean canToggle(WoodMatrix.WoodSet wood) {
        String mod = namespace(wood.woodId());
        return payload.everyCompat().installed() && (!mod.equals("minecraft")
                || payload.everyCompat().woodTypes().getOrDefault(mod, Map.of()).containsKey(WoodOrigins.path(wood.woodId())));
    }

    private static String namespace(String id) {
        return id.substring(0, Math.max(0, id.indexOf(':')));
    }

    private WoodMatrix.DecorMod decorAt(double mouseX, double mouseY) {
        int y = top + 44 - WOOD_HEADER;
        int column = (int) Math.floor((mouseX - left - WOOD_LABEL) / WOOD_CELL);
        var mods = payload.report().woodMatrix().decorMods();
        boolean inside = mouseY >= y && mouseY < y + WOOD_HEADER && column >= 0 && column < woodColumns()
                && woodColumn + column < mods.size();
        return inside ? mods.get(woodColumn + column) : null;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        for (ScrollList<?> list : activeLists()) {
            if (list.drag(mouseY)) {
                return true;
            }
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        activeLists().forEach(ScrollList::stopDrag);
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (tab == Tab.WOOD && (hasShiftDown() || decorAt(mouseX, mouseY) != null)) {
            scrollWood(delta > 0 ? -1 : 1);
            return true;
        }
        for (ScrollList<?> list : activeLists()) {
            if (list.mouseScrolled(mouseX, mouseY, delta)) {
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    // Rendering

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        hoverStack = ItemStack.EMPTY;
        hoverText = List.of();
        renderBackground(graphics);
        panel(graphics);
        switch (tab) {
            case ITEMS -> renderItems(graphics, mouseX, mouseY);
            case RECIPES -> renderRecipes(graphics, mouseX, mouseY);
            case CONFLICTS -> renderConflicts(graphics, mouseX, mouseY);
            case WOOD -> renderWood(graphics, mouseX, mouseY);
            case DRAFT -> renderDraft(graphics, mouseX, mouseY);
        }
        renderStatus(graphics, mouseX, mouseY);
        super.render(graphics, mouseX, mouseY, partialTick);
        if (!hoverStack.isEmpty() && hoverText.isEmpty()) {
            graphics.renderTooltip(font, hoverStack, mouseX, mouseY);
        } else if (!hoverStack.isEmpty()) {
            var lines = new ArrayList<>(getTooltipFromItem(minecraft, hoverStack));
            lines.addAll(hoverText);
            graphics.renderTooltip(font, lines, hoverStack.getTooltipImage(), hoverStack, mouseX, mouseY);
        } else if (!hoverText.isEmpty()) {
            graphics.renderTooltip(font, hoverText, Optional.empty(), mouseX, mouseY);
        }
    }

    private void panel(GuiGraphics graphics) {
        graphics.fill(panelX - 1, panelY - 1, panelX + panelWidth + 1, panelY + panelHeight + 1, 0xFF000000);
        graphics.setColor(0.45F, 0.45F, 0.48F, 1);
        graphics.blit(STONE, panelX, panelY, 0, 0, panelWidth, panelHeight, 16, 16);
        graphics.setColor(1, 1, 1, 1);
        bevel(graphics, panelX, panelY, panelWidth, panelHeight, 2, 0xFF7A7A80, 0xFF1C1C20);
    }

    private static void bevel(GuiGraphics graphics, int x, int y, int width, int height, int size, int light, int dark) {
        graphics.fill(x, y, x + width, y + size, light);
        graphics.fill(x, y, x + size, y + height, light);
        graphics.fill(x + size, y + height - size, x + width, y + height, dark);
        graphics.fill(x + width - size, y + size, x + width, y + height, dark);
    }

    private String fit(String text, int maxWidth) {
        return font.width(text) <= maxWidth ? text
                : font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("..."))) + "...";
    }

    private void text(GuiGraphics graphics, String text, int x, int y, int maxWidth, int color) {
        graphics.drawString(font, fit(text, maxWidth), x, y, color);
    }

    /** Draws as many wrapped lines as fit and returns the next y. */
    private int wrapped(GuiGraphics graphics, String text, int x, int y, int maxWidth, int maxY, int color) {
        for (var line : font.split(Component.literal(text), maxWidth)) {
            if (y + LINE > maxY) {
                break;
            }
            graphics.drawString(font, line, x, y, color);
            y += LINE;
        }
        return y;
    }

    private void checkbox(GuiGraphics graphics, int x, int y, boolean checked, boolean enabled) {
        graphics.fill(x, y, x + 10, y + 10, enabled ? 0xFF101010 : 0xFF303030);
        graphics.renderOutline(x, y, 10, 10, enabled ? 0xFFA0A0A0 : 0xFF505050);
        if (checked) {
            graphics.drawString(font, "x", x + 3, y, enabled ? GREEN : GRAY, false);
        }
    }

    private static boolean inside(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    private static List<Component> lines(String... values) {
        return Arrays.stream(values).filter(value -> value != null && !value.isEmpty())
                .<Component>map(value -> Component.literal(value).withStyle(ChatFormatting.GRAY)).toList();
    }

    private void empty(GuiGraphics graphics, ScrollList<?> list, String text) {
        if (list.rows().isEmpty()) {
            boolean searching = tab != Tab.DRAFT && !searches.getOrDefault(tab, "").isBlank();
            text(graphics, searching ? "No matches." : text, left + 6, top + 26, contentWidth - 12, GRAY);
        }
    }

    private void renderItems(GuiGraphics graphics, int mouseX, int mouseY) {
        itemList.render(graphics, mouseX, mouseY, (row, x, y, width, hovered) -> {
            checkbox(graphics, x + 3, y + 6, staged.hasTag(row.tag(), row.values()) && fixable(row), fixable(row));
            ItemStack stack = row.icon() == null ? ItemStack.EMPTY : items.cycle(List.of(row.icon()));
            graphics.renderItem(stack, x + 17, y + 3);
            text(graphics, row.title(), x + 37, y + 2, width - 40, WHITE);
            boolean bridge = fixable(row) && row.values().get(0).startsWith("#");
            text(graphics, !fixable(row) ? "Empty tag with no known replacement" : bridge ? "add " + row.values().get(0)
                    : "#" + row.tag(), x + 37, y + 12, width - 40, fixable(row) ? AQUA : RED);
            if (hovered) {
                hoverStack = stack;
                hoverText = lines(row.reason());
            }
        });
        empty(graphics, itemList, "Every item is tagged.");
    }

    private void renderRecipes(GuiGraphics graphics, int mouseX, int mouseY) {
        recipeList.render(graphics, mouseX, mouseY, (finding, x, y, width, hovered) -> {
            if (finding == selectedRecipe) {
                graphics.renderOutline(x, y, width, ROW, GOLD);
            }
            checkbox(graphics, x + 3, y + 6, staged.hasRewrite(finding), fixable(finding));
            ItemStack stack = items.cycle(List.of(finding.resultItem()));
            graphics.renderItem(stack, x + 17, y + 3);
            text(graphics, items.name(finding.resultItem()), x + 37, y + 2, width - 40, WHITE);
            text(graphics, items.name(finding.hardcodedItem()) + " -> #" + StagedChanges.plainTag(finding.suggestedTag()),
                    x + 37, y + 12, width - 40, fixable(finding) ? AQUA : GRAY);
            if (hovered && mouseX >= x + CHECKBOX_AREA && mouseX < x + 35) {
                hoverStack = stack;
            } else if (hovered) {
                hoverText = lines(finding.recipeId(), finding.reason(),
                        fixable(finding) ? null : "This recipe cannot be rewritten automatically.");
            }
        });
        empty(graphics, recipeList, "No recipe needs a specific vanilla item.");
        HardcodedRecipeFinding finding = selectedRecipe;
        if (finding == null) {
            return;
        }
        String tag = "#" + StagedChanges.plainTag(finding.suggestedTag());
        int y = renderRecipe(graphics, finding.recipeId(), finding.resultItem(), finding, mouseX, mouseY);
        if (y + 18 <= bottom) {
            slotItem(graphics, items.cycle(List.of(finding.hardcodedItem())), 1, sideX + 2, y, mouseX, mouseY, List.of());
            graphics.drawString(font, "->", sideX + 23, y + 5, WHITE);
            slotItem(graphics, items.cycle(List.of(tag)), 1, sideX + 38, y, mouseX, mouseY, lines("Any of " + tag));
            text(graphics, tag, sideX + 58, y + 5, sideWidth - 58, AQUA);
            y += 20;
        }
        wrapped(graphics, finding.reason(), sideX, y, sideWidth, bottom, GRAY);
    }

    /** Draws the name, type and 3x3 grid in the side column and returns the next y. */
    private int renderRecipe(GuiGraphics graphics, String recipe, String result, HardcodedRecipeFinding finding,
                             int mouseX, int mouseY) {
        RecipeGridInfo grid = grids.get(recipe);
        int y = top + 19;
        text(graphics, items.name(result), sideX, y, sideWidth, WHITE);
        y += LINE;
        String shape = grid == null ? "" : WoodOrigins.path(String.valueOf(grid.recipeType()));
        text(graphics, shape.isEmpty() ? recipe : shape, sideX, y, sideWidth, GRAY);
        if (inside(mouseX, mouseY, sideX, top + 19, sideWidth, 2 * LINE)) {
            hoverText = lines(recipe);
        }
        y += LINE + 1;
        if (grid == null) {
            return wrapped(graphics, "No preview is available for this recipe.", sideX, y, sideWidth, bottom, GRAY) + 2;
        }
        int x = sideX + (sideWidth - RECIPE_WIDTH) / 2;
        graphics.fill(x, y, x + RECIPE_WIDTH, y + RECIPE_HEIGHT, 0xFFC6C6C6);
        bevel(graphics, x, y, RECIPE_WIDTH, RECIPE_HEIGHT, 1, WHITE, 0xFF555555);
        if (singleInput(grid)) {
            return renderSingleInput(graphics, grid, recipe, finding, x, y, mouseX, mouseY);
        }
        // The grid, arrow and result slot of the vanilla crafting table.
        graphics.blit(CRAFTING, x + 5, y + 5, 29, 16, 116, 54);
        for (int slot = 0; slot < 9; slot++) {
            List<String> candidates = grid.slots3x3().get(slot);
            if (candidates.isEmpty()) {
                continue;
            }
            int slotX = x + 6 + slot % 3 * 18;
            int slotY = y + 6 + slot / 3 * 18;
            String original = null;
            String replacement = null;
            for (String candidate : candidates) {
                String tag = finding != null && candidate.equals(finding.hardcodedItem()) ? finding.suggestedTag()
                        : staged.replacement(recipe, candidate);
                if (tag != null) {
                    original = candidate;
                    replacement = "#" + StagedChanges.plainTag(tag);
                    break;
                }
            }
            if (replacement != null) {
                graphics.fill(slotX, slotY, slotX + 16, slotY + 16, 0xFF6FA84F);
                graphics.renderOutline(slotX - 1, slotY - 1, 18, 18, GOLD);
            }
            List<String> shown = replacement == null ? candidates : List.of(replacement);
            slotItem(graphics, items.cycle(shown), 1, slotX, slotY, mouseX, mouseY, replacement == null
                    ? lines(candidates.stream().filter(value -> value.startsWith("#")).toArray(String[]::new))
                    : lines("Was " + items.name(original), "Accepts " + replacement));
        }
        slotItem(graphics, items.cycle(List.of(grid.outputItemId())), grid.outputCount(), x + 100, y + 24,
                mouseX, mouseY, List.of());
        return y + RECIPE_HEIGHT + 4;
    }

    /** Cooking recipes, and other one-input non-crafting recipes, have no 3x3 grid. */
    private static boolean singleInput(RecipeGridInfo grid) {
        String type = WoodOrigins.path(String.valueOf(grid.recipeType()));
        if (COOKING_TYPES.contains(type)) {
            return true;
        }
        long filled = grid.slots3x3().stream().filter(slot -> !slot.isEmpty()).count();
        return !grid.shaped() && filled == 1 && !type.startsWith("crafting");
    }

    /** Draws a furnace-style layout: one input slot, the arrow and the result slot, under the recipe type. */
    private int renderSingleInput(GuiGraphics graphics, RecipeGridInfo grid, String recipe, HardcodedRecipeFinding finding,
                                  int x, int y, int mouseX, int mouseY) {
        String type = WoodOrigins.path(String.valueOf(grid.recipeType()));
        String label = type.isEmpty() ? "Recipe" : Character.toUpperCase(type.charAt(0)) + type.substring(1).replace('_', ' ');
        graphics.drawString(font, label, x + (RECIPE_WIDTH - font.width(label)) / 2, y + 4, 0xFF404040, false);
        // Pieces of the vanilla crafting table texture: one slot, the arrow and the big result slot.
        graphics.blit(CRAFTING, x + 20, y + 25, 29, 16, 18, 18);
        graphics.blit(CRAFTING, x + 46, y + 23, 84, 32, 34, 22);
        graphics.blit(CRAFTING, x + 84, y + 21, 119, 30, 26, 26);
        List<String> candidates = grid.slots3x3().stream().filter(slot -> !slot.isEmpty()).findFirst().orElse(List.of());
        if (!candidates.isEmpty()) {
            String original = null;
            String replacement = null;
            for (String candidate : candidates) {
                String tag = finding != null && candidate.equals(finding.hardcodedItem()) ? finding.suggestedTag()
                        : staged.replacement(recipe, candidate);
                if (tag != null) {
                    original = candidate;
                    replacement = "#" + StagedChanges.plainTag(tag);
                    break;
                }
            }
            int slotX = x + 21;
            int slotY = y + 26;
            if (replacement != null) {
                graphics.fill(slotX, slotY, slotX + 16, slotY + 16, 0xFF6FA84F);
                graphics.renderOutline(slotX - 1, slotY - 1, 18, 18, GOLD);
            }
            List<String> shown = replacement == null ? candidates : List.of(replacement);
            slotItem(graphics, items.cycle(shown), 1, slotX, slotY, mouseX, mouseY, replacement == null
                    ? lines(candidates.stream().filter(value -> value.startsWith("#")).toArray(String[]::new))
                    : lines("Was " + items.name(original), "Accepts " + replacement));
        }
        slotItem(graphics, items.cycle(List.of(grid.outputItemId())), grid.outputCount(), x + 89, y + 26,
                mouseX, mouseY, List.of());
        return y + RECIPE_HEIGHT + 4;
    }

    private void slotItem(GuiGraphics graphics, ItemStack stack, int count, int x, int y, int mouseX, int mouseY,
                          List<Component> details) {
        graphics.renderItem(stack, x, y);
        if (count > 1) {
            graphics.renderItemDecorations(font, stack, x, y, String.valueOf(count));
        }
        if (inside(mouseX, mouseY, x, y, 16, 16)) {
            hoverStack = stack;
            hoverText = details;
        }
    }

    private void renderConflicts(GuiGraphics graphics, int mouseX, int mouseY) {
        conflictList.render(graphics, mouseX, mouseY, (row, x, y, width, hovered) -> {
            if (row == selectedConflict) {
                graphics.renderOutline(x, y, width, ROW, GOLD);
            }
            if (row instanceof ConflictHeader header) {
                text(graphics, "Same input, different result", x + 3, y + 2, width - 6, GOLD);
                text(graphics, header.finding().conflictingInput(), x + 3, y + 12, width - 6, GRAY);
                if (hovered) hoverText = lines(header.finding().reason(), header.finding().conflictingInput());
            } else if (row instanceof CollisionRow collision) {
                boolean removed = staged.isRemoved(collision.recipe());
                checkbox(graphics, x + 3, y + 6, removed, true);
                ItemStack stack = items.cycle(List.of(collision.result()));
                graphics.renderItem(stack, x + 17, y + 3);
                text(graphics, items.name(collision.result()) + " (" + collision.mod() + ")", x + 37, y + 2, width - 40,
                        removed ? GRAY : WHITE);
                text(graphics, (removed ? "Disabled: " : "Disable ") + collision.recipe(), x + 37, y + 12, width - 40,
                        removed ? RED : GRAY);
                if (hovered && mouseX >= x + CHECKBOX_AREA && mouseX < x + 35) hoverStack = stack;
                else if (hovered) hoverText = lines(collision.recipe());
            } else if (row instanceof GroupRow group) {
                renderGroupRow(graphics, group.group(), x, y, width, hovered, mouseX);
            }
        });
        empty(graphics, conflictList, "No recipe conflicts or duplicate items.");
        if (selectedConflict instanceof CollisionRow collision) {
            int y = renderRecipe(graphics, collision.recipe(), collision.result(), null, mouseX, mouseY);
            wrapped(graphics, collision.finding().reason(), sideX, y, sideWidth, bottom, GRAY);
        } else if (selectedConflict instanceof GroupRow group) {
            renderGroup(graphics, group.group(), mouseX, mouseY);
        }
    }

    private void renderGroupRow(GuiGraphics graphics, DuplicateGroup group, int x, int y, int width, boolean hovered,
                                int mouseX) {
        checkbox(graphics, x + 3, y + 6, staged.hasTag(group.suggestedTag(), StagedChanges.itemIds(group)), true);
        int shown = Math.min(group.items().size(), Math.max(2, (width - 110) / 18));
        for (int index = 0; index < shown; index++) {
            ItemStack stack = items.cycle(List.of(group.items().get(index).id()));
            int iconX = x + 17 + index * 18;
            graphics.renderItem(stack, iconX, y + 3);
            if (hovered && mouseX >= iconX && mouseX < iconX + 18) hoverStack = stack;
        }
        int textX = x + 19 + shown * 18;
        text(graphics, group.normalizedName().replace('_', ' ') + " x" + group.items().size(), textX, y + 2,
                x + width - textX - 2, WHITE);
        text(graphics, "#" + StagedChanges.plainTag(group.suggestedTag()), textX, y + 12, x + width - textX - 2, AQUA);
        if (hovered && hoverStack.isEmpty()) {
            hoverText = lines("Check this to put all " + group.items().size() + " items in #"
                    + StagedChanges.plainTag(group.suggestedTag()));
        }
    }

    private void renderGroup(GuiGraphics graphics, DuplicateGroup group, int mouseX, int mouseY) {
        boolean auInstalled = payload.almostUnified().installed();
        boolean installed = unifiable(group);
        String preferred = installed ? staged.preferredMod(group) : null;
        int y = top + 19;
        text(graphics, "Almost Unified: " + (auInstalled ? "installed" : "not installed"), sideX, y, sideWidth,
                auInstalled ? GREEN : RED);
        wrapped(graphics, installed ? "Click the mod whose item recipes should make."
                : auInstalled ? "Almost Unified ignores this tag." : "Install it to pick one mod's item.",
                sideX, y + LINE, sideWidth, y + 33, GRAY);
        groupList.render(graphics, mouseX, mouseY, (item, x, rowY, width, hovered) -> {
            ItemStack stack = items.cycle(List.of(item.id()));
            graphics.renderItem(stack, x + 2, rowY + 3);
            if (installed) {
                boolean current = item.modId().equals(preferred);
                graphics.fill(x + 21, rowY + 2, x + width - 2, rowY + ROW - 2, current ? 0xFF2F5F2F : 0xFF5A5A5A);
                bevel(graphics, x + 21, rowY + 2, width - 23, ROW - 4, 1, current ? 0xFF1C1C1C : 0xFF9A9A9A,
                        current ? 0xFF5F9F5F : 0xFF2A2A2A);
                text(graphics, (current ? "Using " : "Prefer ") + compactMod(item.modId()), x + 25, rowY + 7, width - 30, WHITE);
            } else {
                text(graphics, items.name(item.id()), x + 22, rowY + 2, width - 24, WHITE);
                text(graphics, item.modId(), x + 22, rowY + 12, width - 24, GRAY);
            }
            if (hovered) {
                hoverStack = stack;
                if (installed) hoverText = lines((item.modId().equals(preferred) ? "Preferred: " : "Prefer ") + item.modId(),
                        "This order applies to every item both mods share.");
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

    private void renderWood(GuiGraphics graphics, int mouseX, int mouseY) {
        WoodMatrix matrix = payload.report().woodMatrix();
        if (woodOrigins == null) {
            woodOrigins = new WoodOrigins(matrix);
        }
        boolean installed = payload.everyCompat().installed();
        int statusX = left + WOOD_LABEL + 4;
        int statusWidth = contentWidth - WOOD_LABEL - 78;
        List<String> warnings = companionWarnings();
        if (!warnings.isEmpty()) {
            text(graphics, String.join(" ", warnings), statusX, top + 3, statusWidth,
                    GOLD);
        } else {
            text(graphics, installed ? "Every Compat installed. Enabled entries generate blocks after a restart."
                    : "Every Compat not installed. Install it to fill the gaps.", statusX, top + 3, statusWidth, installed ? GREEN : RED);
        }
        if (inside(mouseX, mouseY, statusX, top, statusWidth, 14)) {
            hoverText = !warnings.isEmpty() ? lines(warnings.toArray(String[]::new))
                    : lines(installed ? "Click a wood row or a block type to turn it on or off, then restart Minecraft."
                    : "Every Compat makes furniture for modded wood types.");
        }
        legend(graphics, matrix);

        int columns = Math.min(woodColumns(), matrix.decorMods().size() - woodColumn);
        int headerY = top + 44 - WOOD_HEADER;
        for (int column = 0; column < columns; column++) {
            var decor = matrix.decorMods().get(woodColumn + column);
            int x = left + WOOD_LABEL + column * WOOD_CELL;
            if (decor.modId().equals(selectedDecor)) {
                graphics.renderOutline(x, headerY, WOOD_CELL, WOOD_HEADER, GOLD);
            }
            graphics.renderItem(woodOrigins.icon(decor.modId()), x + 4, headerY + 1);
            String initials = initials(decor.name());
            graphics.drawString(font, initials, x + (WOOD_CELL - font.width(initials)) / 2, headerY + 18, WHITE);
        }
        var hoveredDecor = decorAt(mouseX, mouseY);
        if (hoveredDecor != null) {
            hoverText = lines(hoveredDecor.name(), hoveredDecor.modId(), "Click to show only its Every Compat blocks.");
        }

        woodList.render(graphics, mouseX, mouseY, (wood, x, y, width, hovered) ->
                renderWoodRow(graphics, matrix, wood, columns, x, y, hovered, mouseX));
        empty(graphics, woodList, "No wood types found.");
        renderEntries(graphics, mouseX, mouseY, installed);
    }

    private void legend(GuiGraphics graphics, WoodMatrix matrix) {
        int y = top + 17;
        graphics.fill(left, y, left + 5, y + 5, NATIVE);
        graphics.fill(left, y + 8, left + 5, y + 13, GENERATED);
        graphics.fill(left, y + 16, left + 5, y + 21, MISSING);
        graphics.drawString(font, "Native", left + 8, y - 1, GRAY);
        graphics.drawString(font, "Every Comp", left + 8, y + 7, GRAY);
        graphics.drawString(font, "Missing", left + 8, y + 15, GRAY);
        if (matrix.decorMods().isEmpty()) {
            text(graphics, "No furniture mods found.", left + WOOD_LABEL + 4, y + 8, contentWidth - WOOD_LABEL, GRAY);
        }
    }

    private void renderWoodRow(GuiGraphics graphics, WoodMatrix matrix, WoodMatrix.WoodSet wood, int columns,
                               int x, int y, boolean hovered, int mouseX) {
        String mod = namespace(wood.woodId());
        String name = WoodOrigins.path(wood.woodId());
        boolean toggle = canToggle(wood);
        boolean enabled = toggle && staged.woodEnabled(mod, name);
        checkbox(graphics, x + 3, y + 4, enabled, toggle);
        ItemStack stack = items.cycle(List.of(wood.plankId()));
        graphics.renderItem(stack, x + 16, y + 1);
        text(graphics, wood.name(), x + 34, y + 5, WOOD_LABEL - 36, staged.woodStaged(mod, name) ? GOLD
                : toggle && !enabled ? GRAY : WHITE);
        Map<String, Integer> coverage = matrix.coverage().getOrDefault(wood.woodId(), Map.of());
        if (hovered && mouseX < x + WOOD_LABEL) {
            hoverStack = stack;
            hoverText = lines(!payload.everyCompat().installed() ? null : !toggle ? "Every Compat does not generate vanilla wood."
                    : enabled ? "Click to stop Every Compat from using this wood. Its blocks leave tabs & recipes on restart."
                    : "Click to let Every Compat use this wood.");
        }
        for (int column = 0; column < columns; column++) {
            var decor = matrix.decorMods().get(woodColumn + column);
            int count = coverage.getOrDefault(decor.modId(), 0);
            boolean generated = count > 0 && !woodOrigins.isNative(wood.woodId(), decor.modId())
                    && payload.everyCompat().installed();
            int cellX = x + WOOD_LABEL + column * WOOD_CELL;
            graphics.fill(cellX + 1, y + 1, cellX + WOOD_CELL - 1, y + 17, count == 0 ? MISSING : generated ? GENERATED : NATIVE);
            String label = count == 0 ? "-" : String.valueOf(count);
            graphics.drawString(font, label, cellX + (WOOD_CELL - font.width(label)) / 2, y + 5, WHITE);
            if (hovered && mouseX >= cellX && mouseX < cellX + WOOD_CELL) {
                hoverText = lines(wood.name() + " in " + decor.name(), count == 0 ? "No blocks"
                        : count + " blocks, " + (generated ? "from Every Compat" : "native"));
            }
        }
    }

    private void renderEntries(GuiGraphics graphics, int mouseX, int mouseY, boolean installed) {
        int x = entryList.x();
        int width = left + contentWidth - x;
        text(graphics, "EC blocks", x, top + 22, width, WHITE);
        text(graphics, selectedDecor == null ? "All mods" : selectedDecor, x, top + 32, width, GRAY);
        entryList.render(graphics, mouseX, mouseY, (row, rowX, y, rowWidth, hovered) -> {
            int indent = row.name() == null ? 2 : 8;
            checkbox(graphics, rowX + indent, y + 2, entryEnabled(row), installed);
            text(graphics, row.name() == null ? row.mod() : row.name(), rowX + indent + 13, y + 3, rowWidth - indent - 15,
                    row.name() == null ? AQUA : staged.entryStaged(row.mod(), row.name()) ? GOLD : WHITE);
            if (hovered) {
                hoverText = lines(row.name() == null ? "Toggle every block from " + row.mod() : row.mod() + ":" + row.name(),
                        installed && entryEnabled(row) ? "Off hides it from tabs & recipes on restart." : null);
            }
        });
        if (entryList.rows().isEmpty()) {
            wrapped(graphics, !installed ? "Needs Every Compat." : !payload.everyCompat().fileExists()
                            ? "Start the game once with Every Compat to create its config."
                            : "Every Compat lists no blocks for this mod.", x + 3, top + 48, width - 6, bottom, GRAY);
        }
    }

    private static String initials(String name) {
        String[] words = name.replaceAll("[^\\p{L}\\p{N} _-]", "").strip().split("[ _-]+");
        if (words.length == 1) {
            return words[0].substring(0, Math.min(3, words[0].length()));
        }
        var result = new StringBuilder();
        for (String word : words) {
            if (!word.isEmpty() && result.length() < 3) result.append(Character.toUpperCase(word.charAt(0)));
        }
        return result.toString();
    }

    private void renderDraft(GuiGraphics graphics, int mouseX, int mouseY) {
        text(graphics, "Staged changes (click to remove)", left, top, contentWidth - sideWidth - 4, WHITE);
        stagedList.render(graphics, mouseX, mouseY, (entry, x, y, width, hovered) -> {
            graphics.drawString(font, "x", x + 4, y + 4, hovered ? RED : GRAY);
            int textX = x + 14;
            if (entry.icon() != null) {
                graphics.renderItem(items.cycle(List.of(entry.icon())), textX, y + 1);
                textX += 19;
            }
            text(graphics, entry.text(), textX, y + 5, x + width - textX - 2, WHITE);
            if (hovered) hoverText = lines(entry.text(), "Click to remove");
        });
        empty(graphics, stagedList, "Nothing is staged.");
        int y = top;
        for (String count : stagedCounts) {
            text(graphics, count, sideX, y, sideWidth, GRAY);
            y += LINE;
        }
        if (formatButton != null) {
            String target = staged.format().equals("kubejs") ? "To: kubejs folder" : "To: " + payload.targetDescription();
            int targetY = formatButton.getY() + 20;
            text(graphics, target, sideX, targetY, sideWidth, GRAY);
            if (inside(mouseX, mouseY, sideX, targetY, sideWidth, LINE)) {
                hoverText = lines(target);
            }
        }
        y = messageY;
        for (String warning : companionWarnings()) {
            if (y + LINE > bottom) break;
            int warningTop = y;
            y = wrapped(graphics, warning, sideX, y, sideWidth, bottom, GOLD) + 2;
            if (inside(mouseX, mouseY, sideX, warningTop, sideWidth, y - warningTop)) {
                hoverText = lines(warning);
            }
        }
        if (restartRequired && y + LINE <= bottom) {
            graphics.fill(sideX, y - 1, sideX + sideWidth, y + LINE, 0xFF6B4A00);
            text(graphics, "Restart Minecraft required", sideX + 2, y, sideWidth - 4, GOLD);
            y += LINE + 2;
        }
        int messageTop = y;
        y = wrapped(graphics, message, sideX, y, sideWidth, bottom, messageColor);
        if (!message.isEmpty() && inside(mouseX, mouseY, sideX, messageTop, sideWidth, y - messageTop)) {
            hoverText = lines(message);
        }
        List<String> warnings = payload.report().warnings();
        if (!warnings.isEmpty() && y + LINE <= bottom) {
            text(graphics, warnings.size() + " scan warnings", sideX, y, sideWidth, GOLD);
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
        if (staged.everyCompatCount() + staged.almostUnifiedCount() > 0 && !minecraft.isLocalServer()) {
            result.add(DEDICATED_WARNING);
        }
        return result;
    }

    private void renderStatus(GuiGraphics graphics, int mouseX, int mouseY) {
        int y = panelY + panelHeight - 17;
        String count = stagedTotal + " selected" + (dirty ? "*" : "");
        graphics.drawString(font, count, left, y, WHITE);
        int x = left + font.width(count) + 6;
        String status = !message.isEmpty() ? message : restartRequired ? "Restart Minecraft required" : "";
        int color = restartRequired && messageColor == GREEN ? GOLD : messageColor;
        text(graphics, status, x, y, left + bottomTextWidth - x, color);
        if (!status.isEmpty() && inside(mouseX, mouseY, x, y, left + bottomTextWidth - x, LINE)) {
            hoverText = lines(status);
        }
    }
}
