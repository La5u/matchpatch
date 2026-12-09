package dev.lasu.matchpatch.neoforge.client;

import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.BrokenTagFinding;
import dev.lasu.matchpatch.core.analyze.DuplicateGroup;
import dev.lasu.matchpatch.core.analyze.HardcodedRecipeFinding;
import dev.lasu.matchpatch.core.analyze.RecipeCollisionFinding;
import dev.lasu.matchpatch.core.analyze.UntaggedFinding;
import dev.lasu.matchpatch.core.analyze.WoodMatrix;
import dev.lasu.matchpatch.core.config.AlmostUnifiedConfig;
import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.AlmostUnifiedState;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.config.EveryCompatState;
import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.RecipeGridInfo;
import dev.lasu.matchpatch.core.server.PersistentPackApplier;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.fml.ModList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class MatchPatchScreen extends Screen {
    private static final ResourceLocation CRAFTING = ResourceLocation.withDefaultNamespace("textures/gui/container/crafting_table.png");
    private static final String[] TAB_NAMES = {"Items", "Recipes", "Conflicts", "Wood", "Draft"};
    private static final int ROW = 18;
    private static final int GRID_W = 118;
    private static final int GRID_H = 56;
    private static final int SIDE_W = 124;
    private static final int BAR_BUTTON = 44;
    private static final int LABEL_PADDING = 10;
    private static final int PANE_GAP = 6;
    /** Scroll slot of the Every Compat pane. The Draft tab, which has this index, has no list. */
    private static final int ENTRY_LIST = 4;
    private static final int OK_COLOR = 0xFFB0FFB0;
    private static final int ERROR_COLOR = 0xFFFF9090;
    private static final int AMBER = 0xFFC8A060;
    private static final int MUTED = 0xFF909090;

    private OpenUiPayload payload;
    private AuditReport report;
    private final Map<String, RecipeGridInfo> grids = new HashMap<>();
    private final Map<String, List<ItemStack>> stackCache = new HashMap<>();

    // Staged selections.
    private final Set<String> selUntagged = new LinkedHashSet<>();
    private final Set<String> selBroken = new LinkedHashSet<>();
    private final Set<String> selGroups = new LinkedHashSet<>();
    private final Set<String> selRecipes = new LinkedHashSet<>();
    private final Set<String> selRemovals = new LinkedHashSet<>();
    private final Map<String, Map<String, Boolean>> ecWood = new LinkedHashMap<>();
    private final Map<String, Map<String, Boolean>> ecEntries = new LinkedHashMap<>();
    private List<String> auPriorities;
    // Parts of a saved plan that the live audit no longer lists. Kept so they are not lost on apply.
    private final Map<String, LinkedHashSet<String>> extraTags = new LinkedHashMap<>();
    private final Map<String, PatchPlan.RecipeRewrite> extraRewrites = new LinkedHashMap<>();
    private final Set<String> extraRemovals = new LinkedHashSet<>();
    private List<PatchPlan.CustomConversion> conversions = List.of();
    private String format = "datapack";

    private int tab;
    /** First visible row of each list. Whole rows only, so no row is ever cut in half. */
    private final int[] scroll = new int[5];
    private final double[] scrollRemainder = new double[5];
    private String search = "";
    private String woodSearch = "";
    private String projectName = "my_pack";
    private String focusRecipe;
    private String focusConflict;
    private String message;
    private int messageColor = OK_COLOR;
    private boolean restartRequired;
    private boolean busy;
    /** What the in-flight request was, so a response only reloads staged state when it should. */
    private ActionType pendingType;
    /** True once the user changed staged state since the last load or save. */
    private boolean dirty;
    private boolean closeArmed;
    private boolean resetArmed;
    private PatchPlan cachedPlan;
    private static final Set<String> COOKING = Set.of("minecraft:smelting", "minecraft:smoking", "minecraft:blasting",
            "minecraft:campfire_cooking", "minecraft:stonecutting");
    private static final String EC_DISABLE_NOTE = "Disabled entries hide from tabs/recipes after restart";
    /** Every Compat's short module IDs, so its config sections can show the real mod name. */
    private static final Map<String, String> EC_MODULES = Map.ofEntries(
            Map.entry("af", "another_furniture"), Map.entry("db", "decorative_blocks"), Map.entry("q", "quark"),
            Map.entry("fd", "farmersdelight"), Map.entry("hc", "handcrafted"), Map.entry("mcd", "mcwdoors"),
            Map.entry("mcw", "mcwwindows"), Map.entry("mcb", "mcwbridges"), Map.entry("mcfur", "mcwfurnitures"),
            Map.entry("mcr", "mcwroofs"), Map.entry("mct", "mcwtrpdoors"), Map.entry("mcfn", "mcwfences"),
            Map.entry("mcs", "mcwstairs"), Map.entry("sd", "storagedrawers"), Map.entry("sup", "supplementaries"),
            Map.entry("ap", "architects_palette"), Map.entry("tw", "twigs"), Map.entry("c", "create"),
            Map.entry("rfm", "refurbished_furniture"));

    private int px, py, pw, ph, cx, cy, cw, ch;
    private ItemStack hoverStack = ItemStack.EMPTY;
    private List<Component> hoverText;

    public MatchPatchScreen(OpenUiPayload payload) {
        super(Component.literal("Match & Patch"));
        load(payload);
    }

    // ---------------------------------------------------------------- data

    /** A fresh /mp open while the screen is up: reload everything. */
    void reopen(OpenUiPayload next) {
        busy = false;
        pendingType = null;
        load(next);
    }

    boolean isWaiting() {
        return busy;
    }

    /** Replaces the server state shown (applied plan, draft, configs) without touching staged UI edits. */
    private void refreshPayload(OpenUiPayload next) {
        payload = next;
        report = next.report();
        grids.clear();
        next.recipeGrids().forEach(grid -> grids.put(grid.recipeId(), grid));
        cachedPlan = null;
    }

    /** Full reload: staged state is rebuilt from the server's draft or applied plan. */
    void load(OpenUiPayload next) {
        refreshPayload(next);
        dirty = false;
        closeArmed = false;
        DraftState draft = next.draft();
        PatchPlan plan = draft != null && draft.plan() != null ? draft.plan()
                : next.applyState() == null ? null : next.applyState().plan();
        hydrate(plan);
        ecWood.clear();
        ecEntries.clear();
        auPriorities = null;
        if (draft != null) {
            draft.everyCompatEdits().woodTypeToggles().forEach((k, v) -> ecWood.put(k, new LinkedHashMap<>(v)));
            draft.everyCompatEdits().entryToggles().forEach((k, v) -> ecEntries.put(k, new LinkedHashMap<>(v)));
            auPriorities = draft.almostUnifiedEdits().modPriorities() == null ? null
                    : new ArrayList<>(draft.almostUnifiedEdits().modPriorities());
        }
        format = next.packFormat() == null ? "datapack" : next.packFormat();
        if ("kubejs".equals(format) && !next.kubeJsInstalled()) format = "datapack";
        if (minecraft != null) rebuildWidgets();
    }

    private static String bare(String tag) {
        return tag != null && tag.startsWith("#") ? tag.substring(1) : tag;
    }

    private void hydrate(PatchPlan plan) {
        selUntagged.clear();
        selBroken.clear();
        selGroups.clear();
        selRecipes.clear();
        selRemovals.clear();
        extraTags.clear();
        extraRewrites.clear();
        extraRemovals.clear();
        conversions = List.of();
        if (plan == null) return;
        plan.tagAdditions().forEach(add -> extraTags.computeIfAbsent(bare(add.tag()), k -> new LinkedHashSet<>()).addAll(add.items()));
        for (DuplicateGroup group : report.duplicateGroups()) {
            if (take(group.suggestedTag(), group.items().stream().map(DuplicateGroup.Item::id).toList())) selGroups.add(group.id());
        }
        for (UntaggedFinding f : report.untaggedLookalikes()) {
            if (take(f.suggestedTag(), List.of(f.itemId()))) selUntagged.add(f.id());
        }
        for (BrokenTagFinding f : brokenTags()) {
            if (f.suggestedBridgeTag() != null && take(f.tag(), List.of(f.suggestedBridgeTag()))) selBroken.add(f.id());
        }
        extraTags.values().removeIf(Set::isEmpty);
        plan.recipeRewrites().forEach(r -> extraRewrites.put(r.recipeId() + " " + r.fromItem(), r));
        for (HardcodedRecipeFinding f : report.hardcodedRecipes()) {
            PatchPlan.RecipeRewrite r = extraRewrites.get(f.recipeId() + " " + f.hardcodedItem());
            if (r != null && f.rewritable() && (bare(r.toTag()).equals(bare(f.suggestedTag()))
                    || bare(r.toTag()).equals(bare(groupTag(f.duplicateGroupId()))))) {
                selRecipes.add(f.id());
                extraRewrites.remove(f.recipeId() + " " + f.hardcodedItem());
            }
        }
        Set<String> collisionRecipes = new LinkedHashSet<>();
        collisions().forEach(c -> { collisionRecipes.add(c.recipeA()); collisionRecipes.add(c.recipeB()); });
        for (String id : plan.recipeRemovals()) {
            (collisionRecipes.contains(id) ? selRemovals : extraRemovals).add(id);
        }
        conversions = plan.customConversions();
    }

    private boolean take(String tag, List<String> ids) {
        Set<String> members = extraTags.get(bare(tag));
        if (members == null || !members.containsAll(ids)) return false;
        ids.forEach(members::remove);
        return true;
    }

    private String groupTag(String groupId) {
        if (groupId == null) return null;
        return report.duplicateGroups().stream().filter(g -> g.id().equals(groupId)).map(DuplicateGroup::suggestedTag)
                .findFirst().orElse(null);
    }

    private List<BrokenTagFinding> brokenTags() {
        return report.brokenTags() == null ? List.of() : report.brokenTags();
    }

    private List<RecipeCollisionFinding> collisions() {
        return report.recipeCollisions() == null ? List.of() : report.recipeCollisions();
    }

    /** Every staged mutation goes through here, so the plan is rebuilt once per change, not every frame. */
    private void changed() {
        dirty = true;
        closeArmed = false;
        resetArmed = false;
        cachedPlan = null;
        // The last server reply no longer describes what is staged.
        message = null;
    }

    private PatchPlan plan() {
        if (cachedPlan == null) cachedPlan = buildPlan();
        return cachedPlan;
    }

    private PatchPlan buildPlan() {
        Map<String, LinkedHashSet<String>> tags = new LinkedHashMap<>();
        java.util.function.BiConsumer<String, List<String>> add = (tag, items) ->
                tags.computeIfAbsent(bare(tag), k -> new LinkedHashSet<>()).addAll(items);
        Map<String, DuplicateGroup> groups = new HashMap<>();
        report.duplicateGroups().forEach(g -> groups.put(g.id(), g));
        for (UntaggedFinding f : report.untaggedLookalikes()) {
            if (selUntagged.contains(f.id())) add.accept(f.suggestedTag(), List.of(f.itemId()));
        }
        for (DuplicateGroup g : report.duplicateGroups()) {
            if (selGroups.contains(g.id())) add.accept(g.suggestedTag(), g.items().stream().map(DuplicateGroup.Item::id).toList());
        }
        for (BrokenTagFinding f : brokenTags()) {
            if (selBroken.contains(f.id()) && f.suggestedBridgeTag() != null) add.accept(f.tag(), List.of(f.suggestedBridgeTag()));
        }
        extraTags.forEach((tag, items) -> add.accept(tag, List.copyOf(items)));
        Set<String> removals = new LinkedHashSet<>(selRemovals);
        removals.addAll(extraRemovals);
        Map<String, PatchPlan.RecipeRewrite> rewrites = new LinkedHashMap<>();
        for (HardcodedRecipeFinding f : report.hardcodedRecipes()) {
            if (!selRecipes.contains(f.id()) || !f.rewritable() || removals.contains(f.recipeId())) continue;
            DuplicateGroup group = f.duplicateGroupId() == null ? null : groups.get(f.duplicateGroupId());
            String toTag = f.suggestedTag();
            if (group != null) {
                toTag = group.suggestedTag();
                add.accept(group.suggestedTag(), group.items().stream().map(DuplicateGroup.Item::id).toList());
            }
            rewrites.put(f.recipeId() + " " + f.hardcodedItem(), new PatchPlan.RecipeRewrite(f.recipeId(), f.hardcodedItem(), toTag, null));
        }
        extraRewrites.forEach((key, r) -> {
            if (!removals.contains(r.recipeId())) rewrites.putIfAbsent(key, r);
        });
        List<PatchPlan.TagAddition> additions = new ArrayList<>();
        tags.forEach((tag, items) -> { if (!items.isEmpty()) additions.add(new PatchPlan.TagAddition(tag, List.copyOf(items))); });
        return new PatchPlan(report.mcVersion(), report.loader(), PersistentPackApplier.PACK_NAME, additions,
                List.copyOf(rewrites.values()), conversions, List.copyOf(removals));
    }

    private EveryCompatEdits everyCompatEdits() {
        return new EveryCompatEdits(ecWood, ecEntries);
    }

    private AlmostUnifiedEdits almostUnifiedEdits() {
        return new AlmostUnifiedEdits(auPriorities, null);
    }

    private int tagAdditionCount(PatchPlan plan) {
        return plan.tagAdditions().stream().mapToInt(a -> a.items().size()).sum();
    }

    private int ecCount() {
        return ecWood.values().stream().mapToInt(Map::size).sum() + ecEntries.values().stream().mapToInt(Map::size).sum();
    }

    private int stagedCount() {
        PatchPlan plan = plan();
        return tagAdditionCount(plan) + plan.recipeRewrites().size() + plan.recipeRemovals().size()
                + plan.customConversions().size() + ecCount() + (auPriorities == null ? 0 : 1);
    }

    private boolean auUsable() {
        AlmostUnifiedState au = payload.almostUnified();
        return au != null && au.installed() && au.fileExists();
    }

    private boolean ecInstalled() {
        EveryCompatState ec = payload.everyCompat();
        return ec != null && ec.installed();
    }

    // ---------------------------------------------------------------- networking

    private void send(ActionType type) {
        if (busy) return;
        resetArmed = false;
        PatchPlan plan = plan();
        if (type == ActionType.APPLY) {
            if (auPriorities != null && !auUsable()) {
                setMessage(false, payload.almostUnified() != null && payload.almostUnified().installed()
                        ? "Run game once to generate almostunified/unification/materials.json"
                        : "Almost Unified is not installed.");
                return;
            }
        }
        busy = true;
        pendingType = type;
        setMessage(true, "Waiting for server: " + type.name().toLowerCase(Locale.ROOT).replace('_', ' ') + "...");
        ClientPacketHandler.send(this, new ActionRequest(type, plan, everyCompatEdits(), almostUnifiedEdits(), format, projectName));
        rebuildWidgets();
    }

    void onResponse(ActionResponse response) {
        ActionType type = pendingType;
        busy = false;
        pendingType = null;
        restartRequired |= response.restartRequired();
        OpenUiPayload next = response.refreshedPayload();
        if (next != null) {
            switch (type == null ? ActionType.SAVE_DRAFT : type) {
                // These change what is applied or staged on the server, so the UI follows the server.
                case APPLY, UNDO, RESET, IMPORT_PROJECT -> load(next);
                default -> refreshPayload(next);
            }
        }
        if (type == ActionType.SAVE_DRAFT && response.ok()) dirty = false;
        setMessage(response.ok(), response.message());
        rebuildWidgets();
    }

    private void setMessage(boolean ok, String text) {
        messageColor = ok ? OK_COLOR : ERROR_COLOR;
        message = text;
    }

    /** Shortens text with an ellipsis instead of cutting it mid-word. */
    private String fit(String s, int maxWidth) {
        if (font.width(s) <= maxWidth) return s;
        int prefixWidth = maxWidth - font.width("...");
        return prefixWidth < 0 ? "" : font.plainSubstrByWidth(s, prefixWidth).stripTrailing() + "...";
    }

    // ---------------------------------------------------------------- widgets

    @Override
    public boolean isPauseScreen() {
        // A paused integrated server would never answer our requests.
        return false;
    }

    @Override
    protected void init() {
        pw = Math.min(width - 8, 720);
        ph = Math.min(height - 8, 420);
        px = (width - pw) / 2;
        py = (height - ph) / 2;
        cx = px + 6;
        cy = py + 26;
        cw = pw - 12;
        ch = ph - 26 - 26;

        int tabW = (pw - 8) / TAB_NAMES.length;
        int[] counts = tabCounts();
        for (int i = 0; i < TAB_NAMES.length; i++) {
            int index = i;
            String label = TAB_NAMES[i];
            if (counts[i] >= 0) {
                for (String count : new String[] {" " + counts[i], " (" + counts[i] + ")"}) {
                    if (font.width(TAB_NAMES[i] + count) <= tabW - 2 - LABEL_PADDING) label = TAB_NAMES[i] + count;
                }
            }
            button(label, px + 4 + i * tabW, py + 4, tabW - 2, null, i != tab, () -> {
                tab = index;
                if (resetArmed) message = null;
                resetArmed = false;
                rebuildWidgets();
            });
        }

        int by = py + ph - 22;
        int bx = statusRight() + 8;
        button("Save", bx, by, BAR_BUTTON, "Save the staged changes as a draft", !busy, () -> send(ActionType.SAVE_DRAFT));
        button("Apply", bx + BAR_BUTTON + 4, by, BAR_BUTTON, "Write the staged changes, including Every Compat and Almost Unified"
                + " configs, then reload", !busy, () -> send(ActionType.APPLY));
        button("Undo", bx + 2 * (BAR_BUTTON + 4), by, BAR_BUTTON, "Restore the previous apply and companion configs",
                !busy && payload.applyState() != null && payload.applyState().canUndo(), () -> send(ActionType.UNDO));
        button("Close", bx + 3 * (BAR_BUTTON + 4), by, BAR_BUTTON, null, true, this::onClose);

        switch (tab) {
            case 0 -> {
                int w = Math.min(200, cw - 110);
                searchBox(w, "Search items or tags...", search, value -> { search = value; scroll[0] = 0; });
                button("All", cx + w + 4, cy - 1, 36, "Tick every listed row", !busy, () -> selectVisible(true));
                button("None", cx + w + 44, cy - 1, 36, "Untick every listed row", !busy, () -> selectVisible(false));
            }
            case 3 -> searchBox(woodWidth(), "Search woods...", woodSearch, value -> { woodSearch = value; scroll[3] = 0; });
            case 4 -> initDraftTab();
            default -> {}
        }
    }

    /** Vanilla scrolls any label that does not fit its button, so every button goes through here and keeps its padding. */
    private void button(String label, int x, int y, int w, String tooltip, boolean active, Runnable action) {
        Button button = Button.builder(Component.literal(fit(label, w - LABEL_PADDING)), b -> action.run()).bounds(x, y, w, 18).build();
        if (tooltip != null) button.setTooltip(Tooltip.create(Component.literal(tooltip)));
        button.active = active;
        addRenderableWidget(button);
    }

    private void searchBox(int w, String hint, String value, java.util.function.Consumer<String> onChange) {
        EditBox box = new EditBox(font, cx + 1, cy + 1, w - 2, 14, Component.literal("Search"));
        box.setHint(Component.literal(hint));
        box.setValue(value);
        box.setResponder(onChange);
        addRenderableWidget(box);
    }

    /** Right edge of the bottom-left status text. */
    private int statusRight() {
        return px + pw - 4 - (4 * BAR_BUTTON + 3 * 4) - 8;
    }

    private void initDraftTab() {
        int x = cx + cw / 2 + 4;
        int w = cw - cw / 2 - 4;
        int y = cy;
        int half = (w - 4) / 2;
        button("kubejs".equals(format) ? "KubeJS" : "Format: Datapack", x, y, w, payload.kubeJsInstalled()
                ? "Toggle between a datapack and KubeJS scripts" : "KubeJS is not installed", !busy && payload.kubeJsInstalled(), () -> {
            format = "kubejs".equals(format) ? "datapack" : "kubejs";
            changed();
            rebuildWidgets();
        });
        y += 26;
        EditBox name = new EditBox(font, x + 1, y + 1, w - 2, 14, Component.literal("Project name"));
        name.setHint(Component.literal("project name"));
        name.setMaxLength(64);
        name.setFilter(value -> value.matches("[a-zA-Z0-9_-]*"));
        name.setValue(projectName);
        name.setResponder(value -> projectName = value);
        addRenderableWidget(name);
        y += 20;
        button("Export", x, y, half, "Export the staged changes as a project with this name", !busy, () -> send(ActionType.EXPORT_PROJECT));
        button("Import", x + half + 4, y, half, "Load the project with this name", !busy, () -> send(ActionType.IMPORT_PROJECT));
        y += 26;
        button("Clear Draft", x, y, half, "Delete the saved draft", !busy && payload.draft() != null, () -> send(ActionType.CLEAR_DRAFT));
        button("Reset All", x + half + 4, y, half,
                "Delete every file Match & Patch wrote and restore companion configs", !busy, () -> {
            if (resetArmed) {
                send(ActionType.RESET);
            } else {
                resetArmed = true;
                setMessage(false, "Press Reset All again to delete every file Match & Patch wrote and the undo history.");
            }
        });
    }

    private int[] tabCounts() {
        return new int[] {
                report.untaggedLookalikes().size() + brokenTags().size(),
                report.hardcodedRecipes().size(),
                collisions().size() + report.duplicateGroups().size(),
                report.woodMatrix() == null ? 0 : (int) report.woodMatrix().woodSets().stream().filter(MatchPatchScreen::isModded).count(),
                -1
        };
    }

    private void selectVisible(boolean on) {
        if (busy) return;
        for (Row row : itemRows()) {
            if (row.toggle != null && row.selectable) {
                if (row.selected.getAsBoolean() != on) row.toggle.run();
            }
        }
    }

    // ---------------------------------------------------------------- items

    private List<ItemStack> stacks(String id) {
        if (id == null || id.isEmpty()) return List.of();
        return stackCache.computeIfAbsent(id, key -> {
            List<ItemStack> result = new ArrayList<>();
            if (key.startsWith("#")) {
                ResourceLocation rl = ResourceLocation.tryParse(key.substring(1));
                if (rl != null) {
                    BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, rl)).ifPresent(set -> {
                        for (Holder<net.minecraft.world.item.Item> holder : set) result.add(new ItemStack(holder));
                    });
                }
            } else {
                ResourceLocation rl = ResourceLocation.tryParse(key);
                if (rl != null) {
                    BuiltInRegistries.ITEM.getOptional(rl).filter(item -> item != Items.AIR)
                            .ifPresent(item -> result.add(new ItemStack(item)));
                }
            }
            return List.copyOf(result);
        });
    }

    /** The item's in-game name, or a readable form of the ID when the item is not registered. */
    private String itemName(String id) {
        List<ItemStack> found = stacks(id);
        return found.isEmpty() ? readable(id) : found.get(0).getHoverName().getString();
    }

    /** "mod:path/dark_oak_table" becomes "Dark Oak Table". */
    private static String readable(String id) {
        if (id == null) return "?";
        StringBuilder result = new StringBuilder();
        for (String word : id.substring(Math.max(id.indexOf(':'), id.lastIndexOf('/')) + 1).split("[_ ]+")) {
            if (word.isEmpty()) continue;
            if (!result.isEmpty()) result.append(' ');
            result.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return result.isEmpty() ? id : result.toString();
    }

    private static String modName(String modId) {
        if (modId == null) return "Unknown mod";
        String id = EC_MODULES.getOrDefault(modId, modId);
        ModList mods = ModList.get();
        return mods.getModContainerById(modId).map(mod -> mod.getModInfo().getDisplayName())
                .or(() -> mods.getModContainerById(id).map(mod -> mod.getModInfo().getDisplayName()))
                .orElseGet(() -> readable(id));
    }

    /** Result name of one side of a collision. The mod is added when both sides make an item with the same name. */
    private String collisionName(RecipeCollisionFinding c, boolean first) {
        String a = itemName(c.resultA() == null ? c.recipeA() : c.resultA());
        String b = itemName(c.resultB() == null ? c.recipeB() : c.resultB());
        return (first ? a : b) + (a.equals(b) ? " (" + modName(first ? c.modA() : c.modB()) + ")" : "");
    }

    private String groupName(DuplicateGroup group) {
        return group.items().isEmpty() ? readable(group.normalizedName()) : itemName(group.items().get(0).id());
    }

    private ItemStack cycle(List<String> candidates) {
        List<ItemStack> all = new ArrayList<>();
        for (String id : candidates) all.addAll(stacks(id));
        if (all.isEmpty()) return candidates.isEmpty() ? ItemStack.EMPTY : new ItemStack(Items.BARRIER);
        return all.get((int) ((System.currentTimeMillis() / 1000) % all.size()));
    }

    private ItemStack cycle(String id) {
        return id == null ? ItemStack.EMPTY : cycle(List.of(id));
    }

    private void item(GuiGraphics g, ItemStack stack, int x, int y, int mx, int my) {
        if (stack.isEmpty()) return;
        g.renderItem(stack, x, y);
        g.renderItemDecorations(font, stack, x, y);
        if (mx >= x && mx < x + 16 && my >= y && my < y + 16) hoverStack = stack;
    }

    // ---------------------------------------------------------------- rows

    private static final class Row {
        final String key;
        java.util.function.BooleanSupplier selected = () -> false;
        Runnable toggle;
        boolean selectable = true;
        int indent;
        Renderer renderer;
        Runnable focus;
        Clicker clicker;

        Row(String key) {
            this.key = key;
        }
    }

    @FunctionalInterface
    private interface Renderer {
        void draw(GuiGraphics g, int x, int y, int w, int mx, int my);
    }

    @FunctionalInterface
    private interface Clicker {
        boolean click(double mx, int x, int w);
    }

    private Runnable toggler(Set<String> set, String id) {
        return () -> { if (!set.remove(id)) set.add(id); changed(); };
    }

    private boolean matches(String... values) {
        if (search.isBlank()) return true;
        String needle = search.toLowerCase(Locale.ROOT);
        for (String value : values) if (value != null && value.toLowerCase(Locale.ROOT).contains(needle)) return true;
        return false;
    }

    private List<Row> itemRows() {
        List<Row> rows = new ArrayList<>();
        for (UntaggedFinding f : report.untaggedLookalikes()) {
            if (!matches(f.displayName(), f.itemId(), f.suggestedTag(), f.category())) continue;
            Row row = new Row(f.id());
            row.selected = () -> selUntagged.contains(f.id());
            row.toggle = toggler(selUntagged, f.id());
            row.renderer = (g, x, y, w, mx, my) -> {
                ItemStack stack = cycle(f.itemId());
                item(g, stack, x, y + 1, mx, my);
                String tag = "#" + bare(f.suggestedTag());
                int tagW = Math.min(font.width(tag), w / 2);
                text(g, fit(tag, tagW), x + w - tagW - 2, y + 5, 0xFF7FD4FF);
                String name = f.displayName() + ("utility".equalsIgnoreCase(f.category()) ? " [utility]" : "");
                text(g, fit(name, w - tagW - 26), x + 20, y + 5, 0xFFFFFFFF);
                if (hovered(mx, my, x, y, w) && hoverStack.isEmpty()) hoverStack = stack;
            };
            rows.add(row);
        }
        for (BrokenTagFinding f : brokenTags()) {
            if (!matches(f.tag(), f.suggestedBridgeTag(), f.issueKind())) continue;
            Row row = new Row(f.id());
            row.selectable = f.suggestedBridgeTag() != null;
            row.selected = () -> selBroken.contains(f.id());
            row.toggle = toggler(selBroken, f.id());
            row.renderer = (g, x, y, w, mx, my) -> {
                item(g, cycle(f.suggestedBridgeTag() != null ? List.of("#" + bare(f.tag()), "#" + bare(f.suggestedBridgeTag()))
                        : List.of("#" + bare(f.tag()))), x, y + 1, mx, my);
                String bridge = f.suggestedBridgeTag() == null ? "no bridge" : "+ #" + bare(f.suggestedBridgeTag());
                int bw = Math.min(font.width(bridge), w / 2);
                text(g, fit(bridge, bw), x + w - bw - 2, y + 5, 0xFF7FD4FF);
                text(g, fit("Broken #" + bare(f.tag()) + " (" + f.recipeCount() + " recipes)", w - bw - 26),
                        x + 20, y + 5, 0xFFFF8080);
                if (hovered(mx, my, x, y, w) && hoverStack.isEmpty()) hoverText = wrap(f.reason());
            };
            rows.add(row);
        }
        return rows;
    }

    private List<Row> recipeRows() {
        List<Row> rows = new ArrayList<>();
        for (HardcodedRecipeFinding f : report.hardcodedRecipes()) {
            Row row = new Row(f.id());
            row.selectable = f.rewritable();
            row.selected = () -> selRecipes.contains(f.id());
            row.toggle = toggler(selRecipes, f.id());
            row.focus = () -> focusRecipe = f.id();
            row.renderer = (g, x, y, w, mx, my) -> {
                if (f.id().equals(focusRecipe)) g.fill(x - 12, y, x + w, y + ROW, 0x40FFFFFF);
                item(g, new ItemStack(cycle(f.resultItem()).getItem(), Math.max(1, f.resultCount())), x, y + 1, mx, my);
                String label = shortId(f.recipeId()) + "  " + shortId(f.hardcodedItem()) + " -> #" + bare(f.suggestedTag());
                text(g, fit(label, w - 22), x + 20, y + 5, f.rewritable() ? 0xFFFFFFFF : 0xFF909090);
                if (hovered(mx, my, x, y, w) && hoverStack.isEmpty()) hoverText = wrap(f.recipeId() + "\n" + f.reason()
                        + (f.rewritable() ? "" : "\nNot rewritable automatically."));
            };
            rows.add(row);
        }
        return rows;
    }

    private List<Row> conflictRows() {
        List<Row> rows = new ArrayList<>();
        for (RecipeCollisionFinding c : collisions()) {
            Row row = new Row(c.id());
            row.toggle = null;
            row.focus = () -> focusConflict = c.id();
            row.clicker = (mx, x, w) -> {
                if (mx >= x - 12 && mx < x) { toggleRemoval(c.recipeA(), c.recipeB()); return true; }
                int bx = x + w / 2;
                if (mx >= bx - 12 && mx < bx) { toggleRemoval(c.recipeB(), c.recipeA()); return true; }
                return false;
            };
            row.renderer = (g, x, y, w, mx, my) -> {
                if (c.id().equals(focusConflict)) g.fill(x - 12, y, x + w, y + ROW, 0x40FFFFFF);
                int half = w / 2;
                checkbox(g, x - 11, y + 4, selRemovals.contains(c.recipeA()), true);
                item(g, cycle(c.resultA()), x, y + 1, mx, my);
                text(g, fit(collisionName(c, true), half - 34), x + 18, y + 5,
                        selRemovals.contains(c.recipeA()) ? 0xFF808080 : 0xFFFFFFFF);
                int bx = x + half;
                checkbox(g, bx - 11, y + 4, selRemovals.contains(c.recipeB()), true);
                item(g, cycle(c.resultB()), bx, y + 1, mx, my);
                text(g, fit(collisionName(c, false), w - half - 20), bx + 18, y + 5,
                        selRemovals.contains(c.recipeB()) ? 0xFF808080 : 0xFFFFFFFF);
                if (hovered(mx, my, x, y, w) && hoverStack.isEmpty()) {
                    hoverText = wrap(collisionName(c, true) + " vs " + collisionName(c, false)
                            + "\nShared input: " + itemName(c.conflictingInput()));
                }
            };
            rows.add(row);
        }
        for (DuplicateGroup group : report.duplicateGroups()) {
            Row row = new Row(group.id());
            row.selected = () -> selGroups.contains(group.id());
            row.toggle = toggler(selGroups, group.id());
            row.focus = () -> focusConflict = group.id();
            row.renderer = (g, x, y, w, mx, my) -> {
                if (group.id().equals(focusConflict)) g.fill(x - 12, y, x + w, y + ROW, 0x40FFFFFF);
                int ix = x;
                int maxIcons = Math.max(1, Math.min(group.items().size(), (w / 2) / 17));
                for (int i = 0; i < maxIcons; i++) {
                    item(g, cycle(group.items().get(i).id()), ix, y + 1, mx, my);
                    ix += 17;
                }
                text(g, fit(groupName(group), x + w - ix - 4), ix + 4, y + 5, 0xFFFFFFFF);
                if (hovered(mx, my, x, y, w) && hoverStack.isEmpty()) hoverText = wrap(groupName(group)
                        + "\nTick to put all " + group.items().size() + " items in #" + bare(group.suggestedTag()));
            };
            rows.add(row);
        }
        return rows;
    }

    /** A collision must keep one recipe: disabling both would remove the item's only recipe for that input. */
    private void toggleRemoval(String recipeId, String other) {
        if (!selRemovals.remove(recipeId)) {
            if (selRemovals.contains(other)) {
                setMessage(false, "Keep one recipe: re-enable the other one first.");
                return;
            }
            selRemovals.add(recipeId);
        }
        changed();
    }

    private static String shortId(String id) {
        if (id == null) return "?";
        return id.startsWith("minecraft:") ? id.substring(10) : id;
    }

    private static boolean hovered(int mx, int my, int x, int y, int w) {
        return mx >= x && mx < x + w && my >= y && my < y + ROW;
    }

    private List<Component> wrap(String text) {
        List<Component> lines = new ArrayList<>();
        if (text == null) return lines;
        for (String line : text.split("\n")) {
            font.getSplitter().splitLines(line, Math.min(260, width - 24), Style.EMPTY)
                    .forEach(part -> lines.add(Component.literal(part.getString())));
        }
        return lines;
    }

    private void text(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(font, s, x, y, color, false);
    }

    private void checkbox(GuiGraphics g, int x, int y, boolean on, boolean enabled) {
        g.fill(x, y, x + 10, y + 10, enabled ? 0xFFA0A0A0 : 0xFF505050);
        g.fill(x + 1, y + 1, x + 9, y + 9, 0xFF101010);
        if (on) text(g, "x", x + 2, y + 1, enabled ? 0xFFE0E0E0 : MUTED);
    }

    // ---------------------------------------------------------------- list

    private int listTop() {
        return tab == 0 || tab == 3 ? cy + 20 : cy + 12;
    }

    private int listWidth() {
        return tab == 1 || tab == 2 ? cw - SIDE_W - 6 : cw;
    }

    private List<Row> rows() {
        return switch (tab) {
            case 0 -> itemRows();
            case 1 -> recipeRows();
            case 2 -> conflictRows();
            default -> List.of();
        };
    }

    private void renderList(GuiGraphics g, List<Row> rows, int mx, int my) {
        renderRows(g, rows, tab, cx, listWidth(), cy + ch, "Nothing to show here.", mx, my);
    }

    private int visibleRows(int bottom) {
        return Math.max(0, (bottom - listTop()) / ROW);
    }

    private int firstRow(int slot, int size, int visible) {
        return scroll[slot] = Math.min(scroll[slot], Math.max(0, size - visible));
    }

    /** Draws whole rows only, from listTop() down to bottom. */
    private void renderRows(GuiGraphics g, List<Row> rows, int slot, int x, int w, int bottom, String empty, int mx, int my) {
        int top = listTop();
        int visible = visibleRows(bottom);
        if (visible == 0) return;
        int height = visible * ROW;
        int max = Math.max(0, rows.size() - visible);
        int start = firstRow(slot, rows.size(), visible);
        g.fill(x, top, x + w, top + height, 0x60000000);
        boolean inside = mx >= x && mx < x + w && my >= top && my < top + height;
        for (int i = start; i < Math.min(rows.size(), start + visible); i++) {
            int y = top + (i - start) * ROW;
            Row row = rows.get(i);
            if (i % 2 == 1) g.fill(x, y, x + w, y + ROW, 0x18FFFFFF);
            if (row.toggle != null) checkbox(g, x + 3 + row.indent, y + 4, row.selected.getAsBoolean(), row.selectable);
            row.renderer.draw(g, x + 16 + row.indent, y, w - 20 - row.indent, inside ? mx : -1, inside ? my : -1);
        }
        if (max > 0) {
            int barH = Math.max(12, height * visible / rows.size());
            int barY = top + (height - barH) * start / max;
            g.fill(x + w - 3, barY, x + w, barY + barH, 0xFF707070);
        }
        if (rows.isEmpty()) {
            int y = top + 6;
            for (FormattedCharSequence line : font.split(Component.literal(empty), w - 12)) {
                if (y + font.lineHeight > top + height) break;
                g.drawString(font, line, x + 6, y, MUTED, false);
                y += 10;
            }
        }
    }

    private boolean clickList(double mx, double my) {
        return clickRows(rows(), tab, cx, listWidth(), cy + ch, mx, my);
    }

    private boolean clickRows(List<Row> rows, int slot, int x, int w, int bottom, double mx, double my) {
        int top = listTop();
        int visible = visibleRows(bottom);
        if (mx < x || mx >= x + w || my < top || my >= top + visible * ROW) return false;
        int index = (int) ((my - top) / ROW) + firstRow(slot, rows.size(), visible);
        if (index >= rows.size()) return false;
        Row row = rows.get(index);
        if (row.clicker != null && row.clicker.click(mx, x + 16, w - 20)) return true;
        boolean onBox = mx < x + 16;
        if (row.toggle != null && row.selectable && (onBox || row.focus == null)) {
            row.toggle.run();
        } else if (row.focus != null) {
            row.focus.run();
            if (row.toggle != null && row.selectable && hasShiftDown()) row.toggle.run();
        }
        return true;
    }

    // ---------------------------------------------------------------- side panels

    private void renderGrid(GuiGraphics g, RecipeGridInfo grid, int x, int y, String highlight, List<String> replacement,
                            int mx, int my) {
        if (grid != null && COOKING.contains(grid.recipeType())) {
            renderFurnace(g, grid, x, y, highlight, replacement, mx, my);
            return;
        }
        g.blit(CRAFTING, x, y, 29, 16, GRID_W, GRID_H);
        if (grid == null) {
            text(g, "No preview", x + 4, y + 22, 0xFF404040);
            return;
        }
        for (int i = 0; i < 9; i++) {
            List<String> slot = grid.slots3x3().get(i);
            int sx = x + 1 + (i % 3) * 18;
            int sy = y + 1 + (i / 3) * 18;
            boolean marked = highlight != null && (slot.contains(highlight) || slot.contains(bare(highlight))
                    || slot.contains("#" + bare(highlight)));
            List<String> shown = slot;
            if (marked) {
                boolean patched = replacement != null;
                g.fill(sx, sy, sx + 16, sy + 16, patched ? 0xA040C040 : 0xA0D04040);
                if (patched) shown = replacement;
            }
            item(g, cycle(shown), sx, sy, mx, my);
        }
        ItemStack out = cycle(grid.outputItemId());
        if (!out.isEmpty()) item(g, new ItemStack(out.getItem(), Math.max(1, grid.outputCount())), x + 95, y + 19, mx, my);
    }

    /** Single-input recipes: one input, an arrow, one output, so nobody reads them as crafting. */
    private void renderFurnace(GuiGraphics g, RecipeGridInfo grid, int x, int y, String highlight, List<String> replacement,
                               int mx, int my) {
        g.fill(x, y, x + GRID_W, y + GRID_H, 0xFFC6C6C6);
        g.renderOutline(x, y, GRID_W, GRID_H, 0xFF373737);
        String type = grid.recipeType().substring(grid.recipeType().indexOf(':') + 1).replace('_', ' ');
        text(g, fit(type.substring(0, 1).toUpperCase(Locale.ROOT) + type.substring(1), GRID_W - 6),
                x + 4, y + 4, 0xFF404040);
        List<String> input = grid.slots3x3().stream().filter(slot -> !slot.isEmpty()).findFirst().orElse(List.of());
        int sx = x + 18;
        int sy = y + 26;
        slot(g, sx, sy);
        boolean marked = highlight != null && (input.contains(highlight) || input.contains(bare(highlight))
                || input.contains("#" + bare(highlight)));
        List<String> shown = input;
        if (marked) {
            g.fill(sx, sy, sx + 16, sy + 16, replacement != null ? 0xA040C040 : 0xA0D04040);
            if (replacement != null) shown = replacement;
        }
        item(g, cycle(shown), sx, sy, mx, my);
        // Arrow: shaft plus a stepped head.
        int ax = x + 44;
        int ay = sy + 7;
        g.fill(ax, ay, ax + 22, ay + 3, 0xFF5A5A5A);
        for (int i = 0; i < 5; i++) g.fill(ax + 22 + i, ay - 4 + i, ax + 23 + i, ay + 7 - i, 0xFF5A5A5A);
        int ox = x + 80;
        slot(g, ox - 4, sy - 4, 24);
        ItemStack out = cycle(grid.outputItemId());
        if (!out.isEmpty()) item(g, new ItemStack(out.getItem(), Math.max(1, grid.outputCount())), ox, sy, mx, my);
    }

    private void slot(GuiGraphics g, int x, int y) {
        slot(g, x - 1, y - 1, 18);
    }

    private void slot(GuiGraphics g, int x, int y, int size) {
        g.fill(x, y, x + size, y + size, 0xFF8B8B8B);
        g.fill(x, y, x + size - 1, y + 1, 0xFF373737);
        g.fill(x, y, x + 1, y + size - 1, 0xFF373737);
        g.fill(x + 1, y + size - 1, x + size, y + size, 0xFFFFFFFF);
        g.fill(x + size - 1, y + 1, x + size, y + size, 0xFFFFFFFF);
    }

    private void renderRecipeSide(GuiGraphics g, int mx, int my) {
        int x = cx + cw - SIDE_W;
        int y = listTop();
        g.fill(x, y, x + SIDE_W, cy + ch, 0x60000000);
        HardcodedRecipeFinding f = report.hardcodedRecipes().stream().filter(r -> r.id().equals(focusRecipe)).findFirst()
                .orElse(report.hardcodedRecipes().isEmpty() ? null : report.hardcodedRecipes().get(0));
        if (f == null) return;
        focusRecipe = f.id();
        boolean on = selRecipes.contains(f.id());
        text(g, fit(shortId(f.recipeId()), SIDE_W - 6), x + 3, y + 3, 0xFFFFFFFF);
        String tag = groupTag(f.duplicateGroupId());
        tag = "#" + bare(tag != null ? tag : f.suggestedTag());
        renderGrid(g, grids.get(f.recipeId()), x + 3, y + 14, f.hardcodedItem(), on ? List.of(tag) : null, mx, my);
        int ty = y + 14 + GRID_H + 4;
        text(g, "Hardcoded:", x + 3, ty, 0xFFFF8080);
        item(g, cycle(f.hardcodedItem()), x + SIDE_W - 20, ty - 4, mx, my);
        ty += 16;
        text(g, "Tag:", x + 3, ty, 0xFF80FF80);
        item(g, cycle(tag), x + SIDE_W - 20, ty - 4, mx, my);
        ty += 14;
        for (FormattedCharSequence line : font.split(Component.literal(tag), SIDE_W - 6)) {
            g.drawString(font, line, x + 3, ty, 0xFF7FD4FF, false);
            ty += 9;
        }
        ty += 2;
        text(g, on ? "Staged (rewrite)" : "Click box to stage", x + 3, ty, on ? 0xFF55DD55 : 0xFF909090);
    }

    private final List<int[]> preferButtons = new ArrayList<>();
    private final List<String> preferMods = new ArrayList<>();

    private void renderConflictSide(GuiGraphics g, int mx, int my) {
        preferButtons.clear();
        preferMods.clear();
        int x = cx + cw - SIDE_W;
        int y = listTop();
        g.fill(x, y, x + SIDE_W, cy + ch, 0x60000000);
        RecipeCollisionFinding c = collisions().stream().filter(r -> r.id().equals(focusConflict)).findFirst().orElse(null);
        if (c != null) {
            text(g, fit(collisionName(c, true), SIDE_W - 6), x + 3, y + 3,
                    selRemovals.contains(c.recipeA()) ? 0xFF808080 : 0xFFFFFFFF);
            renderGrid(g, grids.get(c.recipeA()), x + 3, y + 13, c.conflictingInput(), null, mx, my);
            int y2 = y + 13 + GRID_H + 4;
            text(g, fit(collisionName(c, false), SIDE_W - 6), x + 3, y2,
                    selRemovals.contains(c.recipeB()) ? 0xFF808080 : 0xFFFFFFFF);
            renderGrid(g, grids.get(c.recipeB()), x + 3, y2 + 10, c.conflictingInput(), null, mx, my);
            return;
        }
        DuplicateGroup group = report.duplicateGroups().stream().filter(r -> r.id().equals(focusConflict)).findFirst().orElse(null);
        if (group == null) {
            int ty = y + 4;
            for (FormattedCharSequence line : font.split(Component.literal(
                    "Select a collision to preview both recipes, or a material duplicate group to set Almost Unified priority."), SIDE_W - 6)) {
                g.drawString(font, line, x + 3, ty, 0xFFB0B0B0, false);
                ty += 9;
            }
            return;
        }
        text(g, fit(groupName(group), SIDE_W - 6), x + 3, y + 3, 0xFFFFFFFF);
        int ty = y + 14;
        // Almost Unified only handles material tags (ingots, ores, ...). It ignores furniture and other duplicates.
        boolean unifiable = AlmostUnifiedConfig.isUnifiableTag(group.suggestedTag());
        String top = unifiable ? preferredMod(group) : null;
        Set<String> mods = new LinkedHashSet<>();
        for (DuplicateGroup.Item it : group.items()) {
            if (ty > cy + ch - 18) break;
            item(g, cycle(it.id()), x + 3, ty, mx, my);
            text(g, fit(modName(it.modId()), SIDE_W - 26), x + 22, ty + 4, it.modId().equals(top) ? 0xFF55DD55 : 0xFFFFFFFF);
            mods.add(it.modId());
            ty += 17;
        }
        if (!unifiable) return;
        ty += 2;
        if (!auUsable()) {
            String note = payload.almostUnified() != null && payload.almostUnified().installed()
                    ? "Run game once to generate almostunified/unification/materials.json"
                    : "Install Almost Unified to pick a preferred mod.";
            for (FormattedCharSequence line : font.split(Component.literal(note), SIDE_W - 6)) {
                if (ty > cy + ch - 9) break;
                g.drawString(font, line, x + 3, ty, AMBER, false);
                ty += 9;
            }
            return;
        }
        for (String mod : mods) {
            if (ty > cy + ch - 14) break;
            boolean hover = mx >= x + 3 && mx < x + SIDE_W - 3 && my >= ty && my < ty + 13;
            g.fill(x + 3, ty, x + SIDE_W - 3, ty + 13, mod.equals(top) ? 0xFF2E6B2E : hover ? 0xFF6060A0 : 0xFF404060);
            g.renderOutline(x + 3, ty, SIDE_W - 6, 13, 0xFF000000);
            // Long mod IDs drop the "Prefer" prefix; the tooltip always has the full label.
            String name = modName(mod);
            String label = "Prefer " + name;
            if (font.width(label) > SIDE_W - 14) label = fit(name, SIDE_W - 14);
            text(g, label, x + 6, ty + 3, 0xFFFFFFFF);
            if (hover) hoverText = wrap("Prefer " + name + " in Almost Unified");
            preferButtons.add(new int[] {x + 3, ty, SIDE_W - 6, 13});
            preferMods.add(mod);
            ty += 15;
        }
    }

    private boolean clickPrefer(double mx, double my) {
        for (int i = 0; i < preferButtons.size(); i++) {
            int[] b = preferButtons.get(i);
            if (mx >= b[0] && mx < b[0] + b[2] && my >= b[1] && my < b[1] + b[3]) {
                String mod = preferMods.get(i);
                // preferMod keeps "minecraft" first, so one click can never replace vanilla items pack-wide.
                List<String> next = AlmostUnifiedConfig.preferMod(priorities(), mod);
                auPriorities = next.equals(payload.almostUnified().modPriorities()) ? null : next;
                changed();
                boolean vanillaGroup = focusedGroupHasMinecraft();
                setMessage(true, "Staged Almost Unified priority: " + mod + (("minecraft".equals(mod)) ? " first."
                        : " right after minecraft.") + (vanillaGroup && !"minecraft".equals(mod)
                        ? " This group has a vanilla item, so minecraft still wins here." : "") + " Apply, then restart.");
                return true;
            }
        }
        return false;
    }

    private List<String> priorities() {
        return auPriorities != null ? auPriorities
                : payload.almostUnified() == null ? List.of() : payload.almostUnified().modPriorities();
    }

    /** The mod Almost Unified would pick for this group: the first listed priority that the group contains. */
    private String preferredMod(DuplicateGroup group) {
        Set<String> mods = new LinkedHashSet<>();
        group.items().forEach(item -> mods.add(item.modId()));
        return priorities().stream().filter(mods::contains).findFirst().orElse(null);
    }

    private boolean focusedGroupHasMinecraft() {
        return report.duplicateGroups().stream().filter(g -> g.id().equals(focusConflict)).findFirst()
                .map(g -> g.items().stream().anyMatch(item -> "minecraft".equals(item.modId()))).orElse(false);
    }

    // ---------------------------------------------------------------- wood

    /** Every Compat key for a wood: the full path of its ID (same as Forge), never just the last segment. */
    private static String woodName(WoodMatrix.WoodSet wood) {
        String id = wood.woodId();
        return id.substring(id.indexOf(':') + 1);
    }

    private static String woodMod(WoodMatrix.WoodSet wood) {
        String id = wood.woodId();
        int colon = id.indexOf(':');
        return colon < 0 ? "minecraft" : id.substring(0, colon);
    }

    private static boolean isModded(WoodMatrix.WoodSet wood) {
        return !"minecraft".equals(woodMod(wood));
    }

    private boolean woodEnabled(WoodMatrix.WoodSet wood) {
        Boolean staged = ecWood.getOrDefault(woodMod(wood), Map.of()).get(woodName(wood));
        if (staged != null) return staged;
        Map<String, Boolean> state = payload.everyCompat() == null ? null : payload.everyCompat().woodTypes().get(woodMod(wood));
        return state == null || state.getOrDefault(woodName(wood), true);
    }

    private boolean entryEnabled(String mod, String name) {
        Boolean staged = ecEntries.getOrDefault(mod, Map.of()).get(name);
        return staged != null ? staged : payload.everyCompat().entries().get(mod).get(name);
    }

    private boolean disableStaged() {
        return ecWood.values().stream().anyMatch(map -> map.containsValue(false))
                || ecEntries.values().stream().anyMatch(map -> map.containsValue(false));
    }

    private void stage(Map<String, Map<String, Boolean>> edits, Map<String, Map<String, Boolean>> state,
                       String mod, String name, boolean value) {
        Map<String, Boolean> current = state == null ? null : state.get(mod);
        boolean original = current == null || current.getOrDefault(name, true);
        Map<String, Boolean> map = edits.computeIfAbsent(mod, k -> new LinkedHashMap<>());
        if (value == original) map.remove(name); else map.put(name, value);
        if (map.isEmpty()) edits.remove(mod);
    }

    private void stageEntries(String mod, Set<String> names, boolean value) {
        names.forEach(name -> stage(ecEntries, payload.everyCompat().entries(), mod, name, value));
        changed();
    }

    private static boolean dedicatedServer() {
        return !net.minecraft.client.Minecraft.getInstance().isLocalServer();
    }

    private int woodWidth() {
        return (cw - PANE_GAP) * 54 / 100;
    }

    private int entryX() {
        return cx + woodWidth() + PANE_GAP;
    }

    private int entryWidth() {
        return cx + cw - entryX();
    }

    private List<FormattedCharSequence> disableNote() {
        return disableStaged() ? font.split(Component.literal(EC_DISABLE_NOTE), entryWidth() - 4) : List.of();
    }

    /** The Every Compat list ends above the note when there is one. */
    private int entryBottom() {
        int lines = disableNote().size();
        return cy + ch - (lines == 0 ? 0 : lines * 10 + 3);
    }

    private void count(GuiGraphics g, int have, int total, int x, int y, int w, int color) {
        String label = have + "/" + total;
        text(g, label, x + w - font.width(label) - 2, y + 5, color);
    }

    private List<Row> woodRows() {
        WoodMatrix matrix = report.woodMatrix();
        List<Row> rows = new ArrayList<>();
        if (matrix == null) return rows;
        String needle = woodSearch.strip().toLowerCase(Locale.ROOT);
        boolean canToggle = ecInstalled();
        for (WoodMatrix.WoodSet wood : matrix.woodSets()) {
            if (!isModded(wood)) continue;
            if (!wood.name().toLowerCase(Locale.ROOT).contains(needle) && !wood.woodId().contains(needle)) continue;
            Row row = new Row(wood.woodId());
            if (canToggle) {
                row.selected = () -> woodEnabled(wood);
                row.toggle = () -> {
                    stage(ecWood, payload.everyCompat().woodTypes(), woodMod(wood), woodName(wood), !woodEnabled(wood));
                    changed();
                };
            }
            row.renderer = (g, x, y, w, mx, my) -> {
                Map<String, Integer> coverage = matrix.coverage().getOrDefault(wood.woodId(), Map.of());
                int total = matrix.decorMods().size();
                int coveredCount = (int) matrix.decorMods().stream().filter(mod -> coverage.getOrDefault(mod.modId(), 0) > 0).count();
                List<ItemStack> planks = stacks(wood.plankId());
                if (!planks.isEmpty()) g.renderItem(planks.getFirst(), x, y + 1);
                int countW = font.width(coveredCount + "/" + total) + 6;
                text(g, fit(wood.name(), w - 20 - countW), x + 20, y + 5, canToggle && !woodEnabled(wood) ? MUTED : 0xFFFFFFFF);
                count(g, coveredCount, total, x, y, w, coveredCount == total ? MUTED : AMBER);
                if (hovered(mx, my, x - 16, y, w + 20)) {
                    List<String> covered = new ArrayList<>();
                    List<String> missing = new ArrayList<>();
                    matrix.decorMods().forEach(mod -> (coverage.getOrDefault(mod.modId(), 0) > 0 ? covered : missing).add(mod.name()));
                    hoverText = wrap(wood.name() + " (" + modName(woodMod(wood)) + ")"
                            + (covered.isEmpty() ? "" : "\nCovered: " + String.join(", ", covered))
                            + (missing.isEmpty() ? "" : "\nMissing: " + String.join(", ", missing)));
                }
            };
            rows.add(row);
        }
        return rows;
    }

    /** One row per mod that toggles all its blocks, followed by its blocks. */
    private List<Row> entryRows() {
        List<Row> rows = new ArrayList<>();
        if (!ecInstalled()) return rows;
        payload.everyCompat().entries().forEach((mod, entries) -> {
            String modName = modName(mod);
            Set<String> names = entries.keySet();
            Row header = new Row(mod);
            header.selected = () -> names.stream().allMatch(name -> entryEnabled(mod, name));
            // A partly enabled mod is completed first. Only a fully enabled one is turned off.
            header.toggle = () -> stageEntries(mod, names, !header.selected.getAsBoolean());
            header.renderer = (g, x, y, w, mx, my) -> {
                List<FormattedCharSequence> lines = font.split(Component.literal(modName), w);
                for (int i = 0; i < Math.min(2, lines.size()); i++) {
                    g.drawString(font, lines.get(i), x, y + (lines.size() == 1 ? 5 : 1 + i * 8), 0xFFFFFFFF, false);
                }
                if (hovered(mx, my, x - 16, y, w + 20)) {
                    int on = (int) names.stream().filter(name -> entryEnabled(mod, name)).count();
                    hoverText = wrap(modName + "\n" + on + " of " + names.size() + " block types enabled");
                }
            };
            rows.add(header);
            for (String name : names) {
                Row row = new Row(mod + ":" + name);
                row.indent = 10;
                row.selected = () -> entryEnabled(mod, name);
                row.toggle = () -> stageEntries(mod, Set.of(name), !entryEnabled(mod, name));
                row.renderer = (g, x, y, w, mx, my) -> {
                    text(g, fit(readable(name), w), x, y + 5, entryEnabled(mod, name) ? 0xFFD0D0D0 : MUTED);
                    if (hovered(mx, my, x - 26, y, w + 30)) hoverText = wrap(modName + ": " + readable(name));
                };
                rows.add(row);
            }
        });
        return rows;
    }

    private void renderWood(GuiGraphics g, int mx, int my) {
        renderRows(g, woodRows(), 3, cx, woodWidth(), cy + ch, woodSearch.isBlank() ? "No modded woods found." : "No matching woods.", mx, my);
        int x = entryX();
        text(g, "Every Compat", x + 2, cy + 5, 0xFFFFFFFF);
        String empty = !ecInstalled() ? "Install Every Compat to generate missing wood variants."
                : !payload.everyCompat().fileExists() ? "Start the game once with Every Compat to create its config."
                : "Every Compat lists no blocks.";
        int bottom = entryBottom();
        renderRows(g, entryRows(), ENTRY_LIST, x, entryWidth(), bottom, empty, mx, my);
        int y = bottom + 4;
        for (FormattedCharSequence line : disableNote()) {
            g.drawString(font, line, x + 2, y, AMBER, false);
            y += 10;
        }
    }

    private boolean clickWood(double mx, double my) {
        return clickRows(woodRows(), 3, cx, woodWidth(), cy + ch, mx, my)
                || clickRows(entryRows(), ENTRY_LIST, entryX(), entryWidth(), entryBottom(), mx, my);
    }

    // ---------------------------------------------------------------- draft tab

    private void renderDraft(GuiGraphics g) {
        PatchPlan plan = plan();
        int x = cx + 2;
        int y = cy + 4;
        int w = cw / 2 - 6;
        String[][] lines = {
                {"Tag additions", String.valueOf(tagAdditionCount(plan))},
                {"Recipe rewrites", String.valueOf(plan.recipeRewrites().size())},
                {"Recipe removals", String.valueOf(plan.recipeRemovals().size())},
                {"Custom conversions", String.valueOf(plan.customConversions().size())},
                {"Every Compat", String.valueOf(ecCount())},
                {"Almost Unified", auPriorities == null ? "unchanged" : String.join(", ", auPriorities)},
        };
        g.fill(cx, cy, cx + cw / 2 - 2, cy + ch, 0x60000000);
        text(g, "Staged changes", x + 2, y, 0xFFFFFFFF);
        y += 13;
        for (String[] line : lines) {
            text(g, line[0], x + 4, y, 0xFFD0D0D0);
            String value = fit(line[1], w - font.width(line[0]) - 12);
            text(g, value, x + w - font.width(value), y, "0".equals(line[1]) || "unchanged".equals(line[1]) ? 0xFF808080 : 0xFF55DD55);
            y += 11;
        }
        y += 4;
        text(g, fit("Target: " + payload.targetDescription(), w), x + 2, y, 0xFFB0B0B0);
        y += 11;
        var applied = payload.applyState();
        text(g, fit("Applied: " + (applied == null || applied.plan() == null ? "nothing"
                : applied.format() + (applied.canUndo() ? " (undo available)" : "")), w), x + 2, y, 0xFFB0B0B0);
        y += 11;
        DraftState draft = payload.draft();
        if (draft != null) {
            text(g, fit("Draft saved " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm")
                    .format(new java.util.Date(draft.savedAtEpochMs())), w), x + 2, y, 0xFFB0B0B0);
            y += 11;
        }
        y += 4;
        if ((ecCount() > 0 || auPriorities != null) && dedicatedServer()) {
            for (FormattedCharSequence line : font.split(Component.literal("Dedicated server: companion configs are written"
                    + " on the server. Copy them to every client, or clients cannot join after the restart."), w - 2)) {
                if (y > cy + ch - 10) break;
                g.drawString(font, line, x + 2, y, AMBER, false);
                y += 10;
            }
        }
    }

    // ---------------------------------------------------------------- render & input

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float partial) {
        super.renderBackground(g, mx, my, partial);
        // Dark stone panel with a vanilla-style bevel.
        g.fill(px - 1, py - 1, px + pw + 1, py + ph + 1, 0xFF000000);
        g.fill(px, py, px + pw, py + ph, 0xFF2B2B2B);
        g.fill(px, py, px + pw, py + 1, 0xFF5A5A5A);
        g.fill(px, py, px + 1, py + ph, 0xFF5A5A5A);
        g.fill(px, py + ph - 1, px + pw, py + ph, 0xFF151515);
        g.fill(px + pw - 1, py, px + pw, py + ph, 0xFF151515);
        g.fill(px + 2, py + ph - 25, px + pw - 2, py + ph - 24, 0xFF151515);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partial) {
        super.render(g, mx, my, partial);
        hoverStack = ItemStack.EMPTY;
        hoverText = null;
        switch (tab) {
            case 0 -> renderList(g, itemRows(), mx, my);
            case 1 -> { renderList(g, recipeRows(), mx, my); renderRecipeSide(g, mx, my); }
            case 2 -> {
                text(g, fit("Tick a recipe to disable it, or a duplicate group to share one tag.", cw), cx, cy + 1, 0xFFB0B0B0);
                renderList(g, conflictRows(), mx, my);
                renderConflictSide(g, mx, my);
            }
            case 3 -> renderWood(g, mx, my);
            case 4 -> renderDraft(g);
            default -> {}
        }
        if (tab == 1) text(g, fit("Tick to rewrite the hardcoded item to its tag. Click a row to preview.", cw), cx, cy + 1, 0xFFB0B0B0);
        // The only place for status: the last message, or what is staged when there is none.
        int by = py + ph - 17;
        String staged = stagedCount() + " staged" + (restartRequired ? ", restart required" : "");
        int statusW = statusRight() - px - 8;
        text(g, fit(message != null ? message : staged, statusW), px + 8, by,
                message != null ? messageColor : restartRequired ? AMBER : 0xFFB0B0B0);
        if (mx >= px + 8 && mx < px + 8 + statusW && my >= by - 4 && my < by + 12) {
            hoverText = wrap(message != null ? message + "\n" + staged : staged);
        }
        if (!hoverStack.isEmpty()) {
            g.renderTooltip(font, hoverStack, mx, my);
        } else if (hoverText != null && !hoverText.isEmpty()) {
            g.renderComponentTooltip(font, hoverText, mx, my);
        }
    }

    @Override
    public void onClose() {
        if (dirty && !busy && !closeArmed) {
            closeArmed = true;
            setMessage(false, "Unsaved edits: close again to discard.");
            return;
        }
        super.onClose();
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        // Clicking anywhere else drops focus, so the search box stops swallowing keys.
        setFocused(null);
        // A pending response reloads the staged state, so edits made now would be lost.
        if (button != 0 || busy) return false;
        return switch (tab) {
            case 0, 1 -> clickList(mx, my);
            case 2 -> clickPrefer(mx, my) || clickList(mx, my);
            case 3 -> clickWood(mx, my);
            default -> false;
        };
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        if (tab <= 3) {
            // Touchpads send fractions of a step, so keep the part that is less than a row.
            int slot = tab == 3 && mx >= entryX() ? ENTRY_LIST : tab;
            scrollRemainder[slot] += scrollY * 2;
            int rows = (int) scrollRemainder[slot];
            scrollRemainder[slot] -= rows;
            scroll[slot] = Math.max(0, scroll[slot] - rows);
            return true;
        }
        return super.mouseScrolled(mx, my, scrollX, scrollY);
    }
}
