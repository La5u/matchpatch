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
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class MatchPatchScreen extends Screen {
    private static final ResourceLocation STONE = new ResourceLocation("textures/block/deepslate.png");
    private static final ResourceLocation CRAFTING = new ResourceLocation("textures/gui/container/crafting_table.png");
    private static final int ROW = 22;
    private static final int LINE = 10;
    private static final int CHECKBOX_AREA = 15;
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
    private static final String DEDICATED_WARNING =
            "Dedicated server: copy config/ changes to clients before restarting or clients will be kicked.";
    private static final Pattern ITEM_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Set<String> COOKING_TYPES =
            Set.of("smelting", "smoking", "blasting", "campfire_cooking");

    private enum Tab { ITEMS, RECIPES, CONFLICTS, WOOD, DRAFT }

    /** An untagged item or a broken tag. The values are empty when there is no known fix. */
    private record TagRow(String icon, String title, String reason, String tag, List<String> values) {}

    private sealed interface ConflictRow permits ConflictHeader, CollisionRow, GroupRow {}

    private record ConflictHeader(RecipeCollisionFinding finding, String input) implements ConflictRow {}

    private record CollisionRow(RecipeCollisionFinding finding, String recipe, String other, String result,
                                String mod) implements ConflictRow {}

    private record GroupRow(DuplicateGroup group) implements ConflictRow {}

    /** A null name toggles every entry of the mod. */
    private record EntryRow(String mod, String name, String label) {}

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
    private Tab tab = Tab.ITEMS;
    private HardcodedRecipeFinding selectedRecipe;
    private ConflictRow selectedConflict;
    private String selectedWood;
    private String projectName = "";
    private ActionType pending;
    private boolean dirty;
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
    private EditBox search;
    private EditBox project;
    private final Map<ActionType, Button> serverButtons = new EnumMap<>(ActionType.class);
    private final Map<Tab, Button> tabButtons = new EnumMap<>(Tab.class);
    private Button selectAll;
    private Button formatButton;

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
        loadEntries();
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
        say("", GRAY);
        change.run();
        dirty = true;
        closeWarned = false;
        resetArmed = false;
        changed();
        updateButtons();
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1));
    }

    private void changed() {
        stagedTotal = staged.total();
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
        sideWidth = tab == Tab.WOOD ? contentWidth * 46 / 100
                : Mth.clamp(contentWidth * 2 / 5, RECIPE_WIDTH + 4, tab == Tab.DRAFT ? 230 : 190);
        sideX = left + contentWidth - sideWidth;
        serverButtons.clear();
        tabButtons.clear();
        search = null;
        project = null;
        selectAll = null;
        formatButton = null;
        resetArmed = false;

        int tabWidth = contentWidth / Tab.values().length;
        for (Tab value : Tab.values()) {
            tabButtons.put(value, button("", left + value.ordinal() * tabWidth, panelY + 5, tabWidth - 2, () -> {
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
        button("Close", x, y, 42, this::onClose);
        x -= 44;
        serverButton(ActionType.UNDO, "Undo", x, y, 42);
        x -= 44;
        serverButton(ActionType.APPLY, "Apply", x, y, 42);
        x -= 44;
        serverButton(ActionType.SAVE_DRAFT, "Save", x, y, 42);
        bottomTextWidth = x - left - 6;
        changed();
        filter();
        updateButtons();
    }

    private Button button(String text, int x, int y, int width, Runnable action) {
        Button button = addRenderableWidget(Button.builder(Component.empty(), pressed -> action.run())
                .bounds(x, y, width, 18).build());
        label(button, text);
        return button;
    }

    private Button serverButton(ActionType type, String text, int x, int y, int width) {
        Button button = button(text, x, y, width, () -> send(type));
        serverButtons.put(type, button);
        return button;
    }

    private void label(Button button, String text) {
        label(button, text, ChatFormatting.WHITE);
    }

    private void label(Button button, String text, ChatFormatting color) {
        button.setMessage(Component.literal(fit(text, button.getWidth() - LABEL_PADDING)).withStyle(color));
    }

    private void initSearch() {
        int searchWidth = tab == Tab.WOOD ? mainWidth() : Math.min(220, contentWidth - 90);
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
            selectAll = button("", left + searchWidth + 4, top - 1, 84, this::toggleAll);
        } else if (tab == Tab.WOOD && (payload.everyCompat().installed() || payload.almostUnified().installed())) {
            String description = "Writes companion settings. Apply also saves them.";
            if (!minecraft.isLocalServer()) {
                description += "\n" + DEDICATED_WARNING;
            }
            serverButton(ActionType.SAVE_COMPANION_CONFIG, "Save config", left + contentWidth - 74, top - 1, 74)
                    .setTooltip(Tooltip.create(Component.literal(description)));
        }
    }

    private void initDraft() {
        int y = top;
        int half = sideWidth / 2;
        formatButton = button("", sideX, y, sideWidth, () -> edit(staged::toggleFormat));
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
        serverButton(ActionType.EXPORT_PROJECT, "Export", sideX, y, half - 1);
        serverButton(ActionType.IMPORT_PROJECT, "Import", sideX + half + 1, y, sideWidth - half - 1);
        y += 20;
        serverButton(ActionType.CLEAR_DRAFT, "Clear Draft", sideX, y, half - 1);
        serverButtons.put(ActionType.RESET, button("Reset All", sideX + half + 1, y, sideWidth - half - 1, () -> {
            if (resetArmed) {
                resetArmed = false;
                send(ActionType.RESET);
            } else {
                resetArmed = true;
                say("Click Reset All again to erase all fixes and undo history.", GOLD);
            }
        }));
    }

    private int mainWidth() {
        return contentWidth - sideWidth - 4;
    }

    private void layoutLists() {
        int listTop = top + 19;
        int listHeight = bottom - listTop;
        int mainWidth = mainWidth();
        itemList.bounds(left, listTop, contentWidth, listHeight);
        recipeList.bounds(left, listTop, mainWidth, listHeight);
        conflictList.bounds(left, listTop, mainWidth, listHeight);
        groupList.bounds(sideX, listTop + 34, sideWidth, listHeight - 34);
        woodList.bounds(left, listTop, mainWidth, listHeight);
        // Always leave room for the disable note so that rows do not move under the mouse.
        int noteHeight = font.split(Component.literal(EC_DISABLE_WARNING), sideWidth).size() * LINE + 2;
        entryList.bounds(sideX, listTop + noteHeight, sideWidth, listHeight - noteHeight);
        stagedList.bounds(left, top + 12, mainWidth, bottom - top - 12);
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
                    String inputName = ITEM_ID.matcher(finding.conflictingInput())
                            .replaceAll(id -> Matcher.quoteReplacement(itemName(id.group())));
                    if (matches(finding.recipeA(), finding.recipeB(), itemName(finding.resultA()),
                            itemName(finding.resultB()), finding.conflictingInput(), inputName)) {
                        rows.add(new ConflictHeader(finding, inputName));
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
                        .filter(wood -> !namespace(wood.woodId()).equals("minecraft"))
                        .filter(wood -> matches(wood.name(), wood.woodId()))
                        .sorted(Comparator.comparing(WoodMatrix.WoodSet::name, String.CASE_INSENSITIVE_ORDER)).toList());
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

    private void loadEntries() {
        var rows = new ArrayList<EntryRow>();
        if (payload.everyCompat().installed()) {
            payload.everyCompat().entries().entrySet().stream()
                    .filter(entry -> !entry.getValue().isEmpty())
                    .flatMap(entry -> modName(entry.getKey())
                            .map(name -> new EntryRow(entry.getKey(), null, name)).stream())
                    .sorted(Comparator.comparing(EntryRow::label, String.CASE_INSENSITIVE_ORDER))
                    .forEach(header -> {
                        rows.add(header);
                        payload.everyCompat().entries().get(header.mod()).keySet().stream().sorted()
                                .forEach(name -> rows.add(new EntryRow(header.mod(), name, titleCase(name))));
                    });
        }
        entryList.rows(rows);
    }

    private Optional<String> modName(String module) {
        ModList mods = ModList.get();
        String modId = mods.isLoaded(module) ? module : WoodOrigins.decorMod(module);
        return mods.getModContainerById(modId).map(mod -> mod.getModInfo().getDisplayName());
    }

    private static String titleCase(String id) {
        return Arrays.stream(id.split("[_/ ]+")).filter(word -> !word.isEmpty())
                .map(word -> Character.toUpperCase(word.charAt(0)) + word.substring(1)).collect(Collectors.joining(" "));
    }

    private String itemName(String id) {
        ItemStack stack = items.stack(id);
        return stack.isEmpty() ? titleCase(WoodOrigins.path(id)) : stack.getHoverName().getString();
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
        tabButtons.forEach((value, button) -> label(button, titleCase(value.name().toLowerCase(Locale.ROOT)),
                value == tab ? ChatFormatting.YELLOW : ChatFormatting.WHITE));
        boolean hasPlan = payload.applyState().plan() != null;
        serverButtons.forEach((type, button) -> button.active = pending == null && switch (type) {
            case UNDO -> payload.applyState().canUndo();
            case APPLY -> stagedTotal > 0 || hasPlan;
            case RESET -> hasPlan || payload.applyState().canUndo();
            case EXPORT_PROJECT, IMPORT_PROJECT -> !projectName.isEmpty();
            case SAVE_COMPANION_CONFIG -> staged.everyCompatCount() + staged.almostUnifiedCount() > 0;
            case CLEAR_DRAFT -> dirty || payload.draft() != null || stagedTotal > 0;
            default -> true;
        });
        if (selectAll != null) {
            boolean any = tab == Tab.ITEMS ? itemList.rows().stream().anyMatch(this::fixable)
                    : recipeList.rows().stream().anyMatch(this::fixable);
            selectAll.active = any && pending == null;
            label(selectAll, any && allSelected() ? "Clear shown" : "Select shown");
        }
        if (formatButton != null) {
            boolean kubeJs = staged.format().equals("kubejs");
            label(formatButton, kubeJs ? "KubeJS" : "Format: Datapack");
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
            say("Unsaved changes. Close again to discard.", GOLD);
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
        if (wood != null) {
            selectedWood = wood.woodId();
            if (mouseX < left + CHECKBOX_AREA && payload.everyCompat().installed()) {
                String mod = namespace(wood.woodId());
                String name = WoodOrigins.path(wood.woodId());
                edit(() -> staged.setWood(mod, name, !staged.woodEnabled(mod, name)));
            }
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
        if (font.width(text) <= maxWidth) return text;
        int ellipsisWidth = font.width("...");
        if (maxWidth < ellipsisWidth) return font.plainSubstrByWidth(text, Math.max(0, maxWidth));
        return font.plainSubstrByWidth(text, maxWidth - ellipsisWidth) + "...";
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

    private List<Component> tooltipLines(String... values) {
        return Arrays.stream(values).filter(value -> value != null && !value.isBlank())
                .flatMap(value -> font.getSplitter().splitLines(value, Math.min(280, width - 24), Style.EMPTY).stream())
                .<Component>map(line -> Component.literal(line.getString()).withStyle(ChatFormatting.GRAY)).toList();
    }

    private void empty(GuiGraphics graphics, ScrollList<?> list, String text) {
        if (list.rows().isEmpty()) {
            boolean searching = tab != Tab.DRAFT && !searches.getOrDefault(tab, "").isBlank();
            text(graphics, searching ? "No matches." : text, list.x() + 6, list.y() + 6, list.rowWidth() - 12, GRAY);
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
                text(graphics, header.input(), x + 3, y + 12, width - 6, GRAY);
                if (hovered) hoverText = lines(header.finding().reason(), header.input());
            } else if (row instanceof CollisionRow collision) {
                boolean removed = staged.isRemoved(collision.recipe());
                checkbox(graphics, x + 3, y + 6, removed, true);
                ItemStack stack = items.cycle(List.of(collision.result()));
                graphics.renderItem(stack, x + 17, y + 3);
                text(graphics, itemName(collision.result()) + " (" + collision.mod() + ")", x + 37, y + 2, width - 40,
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
        int shown = Math.min(group.items().size(), 3);
        for (int index = 0; index < shown; index++) {
            ItemStack stack = items.cycle(List.of(group.items().get(index).id()));
            int iconX = x + 17 + index * 18;
            graphics.renderItem(stack, iconX, y + 3);
            if (hovered && mouseX >= iconX && mouseX < iconX + 18) hoverStack = stack;
        }
        int textX = x + 19 + shown * 18;
        text(graphics, groupName(group) + " x" + group.items().size(), textX, y + 2,
                x + width - textX - 2, WHITE);
        text(graphics, "#" + StagedChanges.plainTag(group.suggestedTag()), textX, y + 12, x + width - textX - 2, AQUA);
        if (hovered && hoverStack.isEmpty()) {
            hoverText = lines("Check this to put all " + group.items().size() + " items in #"
                    + StagedChanges.plainTag(group.suggestedTag()));
        }
    }

    private String groupName(DuplicateGroup group) {
        return group.items().stream().map(DuplicateGroup.Item::id).filter(id -> !items.stack(id).isEmpty())
                .map(items::name).findFirst()
                .or(() -> group.items().stream().map(DuplicateGroup.Item::displayName).filter(name -> !name.isBlank()).findFirst())
                .orElseGet(() -> titleCase(group.normalizedName()));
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
                text(graphics, itemName(item.id()), x + 22, rowY + 2, width - 24, WHITE);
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
        woodList.render(graphics, mouseX, mouseY, (wood, x, y, width, hovered) ->
                renderWoodRow(graphics, wood, x, y, width, hovered, mouseX));
        empty(graphics, woodList, "No modded woods found.");
        renderEntries(graphics, mouseX, mouseY);
    }

    private void renderWoodRow(GuiGraphics graphics, WoodMatrix.WoodSet wood, int x, int y, int width, boolean hovered,
                               int mouseX) {
        if (wood.woodId().equals(selectedWood)) {
            graphics.fill(x, y, x + width, y + 18, 0x30FFFFFF);
        }
        String mod = namespace(wood.woodId());
        String name = WoodOrigins.path(wood.woodId());
        boolean toggle = payload.everyCompat().installed();
        boolean enabled = !toggle || staged.woodEnabled(mod, name);
        if (toggle) {
            checkbox(graphics, x + 3, y + 4, enabled, pending == null);
        }
        int iconX = x + (payload.everyCompat().installed() ? 17 : 3);
        ItemStack stack = items.stack(wood.plankId());
        graphics.renderItem(stack, iconX, y + 1);

        WoodMatrix matrix = payload.report().woodMatrix();
        Map<String, Integer> coverage = matrix.coverage().getOrDefault(wood.woodId(), Map.of());
        int total = matrix.decorMods().size();
        long covered = matrix.decorMods().stream().filter(decor -> coverage.getOrDefault(decor.modId(), 0) > 0).count();
        String count = total == 0 ? "" : covered + "/" + total;
        int countX = x + width - 4 - font.width(count);
        graphics.drawString(font, count, countX, y + 5, covered < total ? AMBER : GRAY);
        text(graphics, wood.name(), iconX + 20, y + 5, countX - iconX - 26, enabled ? WHITE : GRAY);
        if (hovered) {
            if (mouseX >= iconX && mouseX < iconX + 16) hoverStack = stack;
            String toggleHint = toggle && mouseX < x + CHECKBOX_AREA
                    ? (enabled ? "Disable Every Compat for this wood" : "Enable Every Compat for this wood") : null;
            hoverText = tooltipLines(hoverStack.isEmpty() ? wood.name() : null,
                    coverageLine("Covered: ", matrix, coverage, true),
                    coverageLine("Missing: ", matrix, coverage, false), toggleHint);
        }
    }

    /** Returns null when no mod is in the wanted state. */
    private static String coverageLine(String label, WoodMatrix matrix, Map<String, Integer> coverage, boolean covered) {
        String mods = matrix.decorMods().stream()
                .filter(decor -> (coverage.getOrDefault(decor.modId(), 0) > 0) == covered)
                .map(WoodMatrix.DecorMod::name).collect(Collectors.joining(", "));
        return mods.isEmpty() ? null : label + mods;
    }

    private void renderEntries(GuiGraphics graphics, int mouseX, int mouseY) {
        boolean installed = payload.everyCompat().installed();
        int headingWidth = serverButtons.containsKey(ActionType.SAVE_COMPANION_CONFIG) ? sideWidth - 78 : sideWidth;
        text(graphics, "Every Compat", sideX, top + 4, headingWidth, WHITE);
        if (staged.disablesEveryCompat()) {
            wrapped(graphics, EC_DISABLE_WARNING, sideX, top + 19, sideWidth, entryList.y(), AMBER);
        }
        entryList.render(graphics, mouseX, mouseY, (row, x, y, width, hovered) -> {
            boolean header = row.name() == null;
            boolean enabled = entryEnabled(row);
            int indent = header ? 3 : 13;
            checkbox(graphics, x + indent, y + 2, enabled, pending == null);
            text(graphics, row.label(), x + indent + 14, y + 3, width - indent - 16, header || enabled ? WHITE : GRAY);
            if (hovered) {
                hoverText = lines(row.label(), header ? "Toggle all blocks" : null);
            }
        });
        if (entryList.rows().isEmpty()) {
            wrapped(graphics, !installed ? "Every Compat is not installed."
                            : !payload.everyCompat().fileExists()
                            ? "Start the game once with Every Compat to create its config."
                            : "Every Compat lists no blocks.", sideX + 6, entryList.y() + 6, sideWidth - 12, bottom, GRAY);
        }
    }

    private void renderDraft(GuiGraphics graphics, int mouseX, int mouseY) {
        text(graphics, "Staged changes (click to remove)", left, top, mainWidth(), WHITE);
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
        if (formatButton != null) {
            String target = staged.format().equals("kubejs") ? "To: kubejs folder" : "To: " + payload.targetDescription();
            int targetY = formatButton.getY() + 20;
            text(graphics, target, sideX, targetY, sideWidth, GRAY);
            if (inside(mouseX, mouseY, sideX, targetY, sideWidth, LINE)) {
                hoverText = lines(target);
            }
        }
        int y = serverButtons.get(ActionType.RESET).getY() + 24;
        for (String warning : companionWarnings()) {
            if (y + LINE > bottom) break;
            int warningTop = y;
            y = wrapped(graphics, warning, sideX, y, sideWidth, bottom, AMBER) + 2;
            if (inside(mouseX, mouseY, sideX, warningTop, sideWidth, y - warningTop)) {
                hoverText = lines(warning);
            }
        }
        List<String> warnings = payload.report().warnings();
        if (!warnings.isEmpty() && y + LINE <= bottom) {
            text(graphics, warnings.size() + " scan warnings", sideX, y, sideWidth, AMBER);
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

    /** The only place for server answers, the restart reminder and the staged count. */
    private void renderStatus(GuiGraphics graphics, int mouseX, int mouseY) {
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
        text(graphics, status, left, y, bottomTextWidth, color);
        if (!status.isBlank() && inside(mouseX, mouseY, left, y, bottomTextWidth, LINE)) {
            hoverText = tooltipLines(status);
        }
    }
}
