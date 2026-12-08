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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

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
    private static final String[] TAB_NAMES = {"Items", "Recipes", "Conflicts", "Wood Matrix", "Draft & Apply"};
    private static final int ROW = 18;
    private static final int GRID_W = 118;
    private static final int GRID_H = 56;
    private static final int SIDE_W = 124;
    private static final int WOOD_HEAD_W = 96;
    private static final int CELL = 18;
    private static final int OK_COLOR = 0xFFB0FFB0;
    private static final int ERROR_COLOR = 0xFFFF9090;
    private static final int AMBER = 0xFFFFB060;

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
    private final int[] scroll = new int[5];
    private int woodColumn;
    private String search = "";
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
    /** Key of an Every Compat disable waiting for a second click. */
    private String armedDisable;
    private PatchPlan cachedPlan;
    private static final Set<String> COOKING = Set.of("minecraft:smelting", "minecraft:smoking", "minecraft:blasting",
            "minecraft:campfire_cooking", "minecraft:stonecutting");
    private static final String EC_DISABLE_NOTE = "Disabled EC entries hide from tabs & recipes on restart";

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
        armedDisable = null;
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
        cachedPlan = null;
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
        if (type == ActionType.SAVE_COMPANION_CONFIG || type == ActionType.APPLY) {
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
                case SAVE_COMPANION_CONFIG -> {
                    refreshPayload(next);
                    if (response.ok()) {
                        // Written to disk: no longer staged. Plan edits made meanwhile stay as they are.
                        ecWood.clear();
                        ecEntries.clear();
                        auPriorities = null;
                    }
                }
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

    private void setNote(String text) {
        messageColor = AMBER;
        message = text;
    }

    /** Shortens text with an ellipsis instead of cutting it mid-word. */
    private String fit(String s, int maxWidth) {
        return font.width(s) <= maxWidth ? s
                : font.plainSubstrByWidth(s, Math.max(0, maxWidth - font.width("..."))).stripTrailing() + "...";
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
            String label = TAB_NAMES[i] + (counts[i] >= 0 ? " (" + counts[i] + ")" : "");
            if (font.width(label) > tabW - 6) label = TAB_NAMES[i].split(" ")[0] + (counts[i] >= 0 ? " " + counts[i] : "");
            Button button = Button.builder(Component.literal(label), b -> { tab = index; resetArmed = false; rebuildWidgets(); })
                    .bounds(px + 4 + i * tabW, py + 4, tabW - 2, 18).build();
            button.active = i != tab;
            addRenderableWidget(button);
        }

        int by = py + ph - 22;
        int bx = px + pw - 4;
        bx -= 44;
        addRenderableWidget(Button.builder(Component.literal("Close"), b -> onClose()).bounds(bx, by, 42, 18).build());
        bx -= 46;
        addAction(Button.builder(Component.literal("Undo"), b -> send(ActionType.UNDO)).bounds(bx, by, 44, 18)
                .tooltip(Tooltip.create(Component.literal("Restore the previous apply and companion configs"))).build(),
                payload.applyState() != null && payload.applyState().canUndo());
        bx -= 52;
        addAction(Button.builder(Component.literal("Apply"), b -> send(ActionType.APPLY)).bounds(bx, by, 50, 18)
                .tooltip(Tooltip.create(Component.literal("Write files and /reload"))).build(), true);
        bx -= 66;
        addAction(Button.builder(Component.literal("Save Draft"), b -> send(ActionType.SAVE_DRAFT)).bounds(bx, by, 64, 18).build(), true);

        switch (tab) {
            case 0 -> {
                EditBox box = new EditBox(font, cx + 1, cy + 1, Math.min(200, cw - 110), 14, Component.literal("Search"));
                box.setHint(Component.literal("Search items or tags..."));
                box.setValue(search);
                box.setResponder(value -> { search = value; scroll[0] = 0; });
                addRenderableWidget(box);
                int x = cx + Math.min(200, cw - 110) + 4;
                addRenderableWidget(Button.builder(Component.literal("All"), b -> selectVisible(true)).bounds(x, cy, 30, 16).build());
                addRenderableWidget(Button.builder(Component.literal("None"), b -> selectVisible(false)).bounds(x + 32, cy, 34, 16).build());
            }
            case 4 -> initDraftTab();
            default -> {}
        }
    }

    private void addAction(Button button, boolean enabled) {
        button.active = enabled && !busy;
        addRenderableWidget(button);
    }

    private void initDraftTab() {
        int x = cx + cw / 2 + 4;
        int w = cw - cw / 2 - 4;
        int y = cy + 2;
        int half = (w - 2) / 2;
        addAction(Button.builder(Component.literal("Format: " + ("kubejs".equals(format) ? "KubeJS" : "Datapack")), b -> {
            format = "kubejs".equals(format) ? "datapack" : "kubejs";
            changed();
            rebuildWidgets();
        }).bounds(x, y, w, 18).tooltip(Tooltip.create(Component.literal(payload.kubeJsInstalled()
                ? "Toggle between a datapack and KubeJS scripts" : "KubeJS is not installed"))).build(), payload.kubeJsInstalled());
        y += 22;
        EditBox name = new EditBox(font, x + 1, y + 2, w - 2, 14, Component.literal("Project name"));
        name.setHint(Component.literal("project name"));
        name.setMaxLength(64);
        name.setFilter(value -> value.matches("[a-zA-Z0-9_-]*"));
        name.setValue(projectName);
        name.setResponder(value -> projectName = value);
        addRenderableWidget(name);
        y += 20;
        addAction(Button.builder(Component.literal("Export Project"), b -> send(ActionType.EXPORT_PROJECT)).bounds(x, y, half, 18).build(), true);
        addAction(Button.builder(Component.literal("Import Project"), b -> send(ActionType.IMPORT_PROJECT)).bounds(x + half + 2, y, half, 18).build(), true);
        y += 22;
        // Save Draft and Undo live in the bottom bar.
        addAction(Button.builder(Component.literal("Clear Draft"), b -> send(ActionType.CLEAR_DRAFT)).bounds(x, y, w, 18).build(),
                payload.draft() != null);
        y += 20;
        addAction(Button.builder(Component.literal("Apply & Reload"), b -> send(ActionType.APPLY)).bounds(x, y, w, 18).build(), true);
        y += 20;
        addAction(Button.builder(Component.literal(resetArmed ? "Sure?" : "Reset All"), b -> {
            if (resetArmed) {
                send(ActionType.RESET);
            } else {
                resetArmed = true;
                setMessage(false, "Press Sure? to delete every file Match & Patch wrote and the undo history.");
                rebuildWidgets();
            }
        }).bounds(x, y, w, 18)
                .tooltip(Tooltip.create(Component.literal("Delete every file Match & Patch wrote and restore companion configs"))).build(), true);
        y += 20;
        addAction(Button.builder(Component.literal("Save Companion Configs"), b -> send(ActionType.SAVE_COMPANION_CONFIG))
                .bounds(x, y, w, 18).tooltip(Tooltip.create(Component.literal(
                        "Write Every Compat / Almost Unified edits only. Requires a restart."))).build(),
                ecCount() > 0 || auPriorities != null);
    }

    private int[] tabCounts() {
        return new int[] {
                report.untaggedLookalikes().size() + brokenTags().size(),
                report.hardcodedRecipes().size(),
                collisions().size() + report.duplicateGroups().size(),
                report.woodMatrix() == null ? 0 : report.woodMatrix().woodSets().size(),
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
                text(g, font.plainSubstrByWidth(tag, tagW), x + w - tagW - 2, y + 5, 0xFF7FD4FF);
                String name = f.displayName() + ("utility".equalsIgnoreCase(f.category()) ? " [utility]" : "");
                text(g, font.plainSubstrByWidth(name, w - tagW - 26), x + 20, y + 5, 0xFFFFFFFF);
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
                text(g, font.plainSubstrByWidth(bridge, bw), x + w - bw - 2, y + 5, 0xFF7FD4FF);
                text(g, font.plainSubstrByWidth("Broken #" + bare(f.tag()) + " (" + f.recipeCount() + " recipes)", w - bw - 26),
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
                text(g, font.plainSubstrByWidth(label, w - 22), x + 20, y + 5, f.rewritable() ? 0xFFFFFFFF : 0xFF909090);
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
                text(g, font.plainSubstrByWidth(shortId(c.recipeA()), half - 34), x + 18, y + 5,
                        selRemovals.contains(c.recipeA()) ? 0xFF808080 : 0xFFFFFFFF);
                int bx = x + half;
                checkbox(g, bx - 11, y + 4, selRemovals.contains(c.recipeB()), true);
                item(g, cycle(c.resultB()), bx, y + 1, mx, my);
                text(g, font.plainSubstrByWidth(shortId(c.recipeB()), w - half - 20), bx + 18, y + 5,
                        selRemovals.contains(c.recipeB()) ? 0xFF808080 : 0xFFFFFFFF);
                if (hovered(mx, my, x, y, w) && hoverStack.isEmpty()) hoverText = wrap("Collision on " + c.conflictingInput()
                        + "\n" + c.recipeA() + " vs " + c.recipeB() + "\nTick a recipe to disable it.");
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
                text(g, font.plainSubstrByWidth(group.normalizedName() + " -> #" + bare(group.suggestedTag()), x + w - ix - 4),
                        ix + 4, y + 5, 0xFFFFE080);
            };
            rows.add(row);
        }
        return rows;
    }

    /** A collision must keep one recipe: disabling both would remove the item's only recipe for that input. */
    private void toggleRemoval(String recipeId, String other) {
        if (!selRemovals.remove(recipeId)) {
            if (selRemovals.contains(other)) {
                setMessage(false, "Keep one of the two recipes: re-enable " + shortId(other) + " first.");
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
        for (String line : text.split("\n")) lines.add(Component.literal(line));
        return lines;
    }

    private void text(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(font, s, x, y, color, false);
    }

    private void checkbox(GuiGraphics g, int x, int y, boolean on, boolean enabled) {
        g.fill(x, y, x + 10, y + 10, enabled ? 0xFFA0A0A0 : 0xFF505050);
        g.fill(x + 1, y + 1, x + 9, y + 9, 0xFF101010);
        if (on) g.fill(x + 2, y + 2, x + 8, y + 8, enabled ? 0xFF55DD55 : 0xFF407040);
    }

    // ---------------------------------------------------------------- list

    private int listTop() {
        return tab == 0 ? cy + 20 : cy + 12;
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
        int top = listTop();
        int height = cy + ch - top;
        int w = listWidth();
        int max = Math.max(0, rows.size() * ROW - height);
        scroll[tab] = Math.max(0, Math.min(scroll[tab], max));
        g.fill(cx, top, cx + w, top + height, 0x60000000);
        g.enableScissor(cx, top, cx + w, top + height);
        int first = scroll[tab] / ROW;
        boolean inside = mx >= cx && mx < cx + w && my >= top && my < top + height;
        for (int i = first; i < rows.size(); i++) {
            int y = top + i * ROW - scroll[tab];
            if (y > top + height) break;
            Row row = rows.get(i);
            if (i % 2 == 1) g.fill(cx, y, cx + w, y + ROW, 0x18FFFFFF);
            if (row.toggle != null) checkbox(g, cx + 3, y + 4, row.selected.getAsBoolean(), row.selectable);
            row.renderer.draw(g, cx + 16, y, w - 20, inside ? mx : -1, inside ? my : -1);
        }
        g.disableScissor();
        if (max > 0) {
            int barH = Math.max(12, height * height / (rows.size() * ROW));
            int barY = top + (height - barH) * scroll[tab] / max;
            g.fill(cx + w - 3, barY, cx + w, barY + barH, 0xFFA0A0A0);
        }
        if (rows.isEmpty()) text(g, "Nothing to show here.", cx + 6, top + 6, 0xFF909090);
    }

    private boolean clickList(double mx, double my) {
        int top = listTop();
        int height = cy + ch - top;
        int w = listWidth();
        if (mx < cx || mx >= cx + w || my < top || my >= top + height) return false;
        List<Row> rows = rows();
        int index = (int) ((my - top + scroll[tab]) / ROW);
        if (index < 0 || index >= rows.size()) return false;
        Row row = rows.get(index);
        if (row.clicker != null && row.clicker.click(mx, cx + 16, w - 20)) return true;
        boolean onBox = mx < cx + 16;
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
        text(g, font.plainSubstrByWidth(type.substring(0, 1).toUpperCase(Locale.ROOT) + type.substring(1), GRID_W - 6),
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
        text(g, font.plainSubstrByWidth(shortId(f.recipeId()), SIDE_W - 6), x + 3, y + 3, 0xFFFFFFFF);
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
            text(g, font.plainSubstrByWidth(shortId(c.recipeA()), SIDE_W - 6), x + 3, y + 3,
                    selRemovals.contains(c.recipeA()) ? 0xFF808080 : 0xFFFFFFFF);
            renderGrid(g, grids.get(c.recipeA()), x + 3, y + 13, c.conflictingInput(), null, mx, my);
            int y2 = y + 13 + GRID_H + 4;
            text(g, font.plainSubstrByWidth(shortId(c.recipeB()), SIDE_W - 6), x + 3, y2,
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
        text(g, font.plainSubstrByWidth(group.normalizedName(), SIDE_W - 6), x + 3, y + 3, 0xFFFFE080);
        int ty = y + 14;
        // Almost Unified only handles material tags (ingots, ores, ...). It ignores furniture and other duplicates.
        boolean unifiable = AlmostUnifiedConfig.isUnifiableTag(group.suggestedTag());
        String top = unifiable ? preferredMod(group) : null;
        Set<String> mods = new LinkedHashSet<>();
        for (DuplicateGroup.Item it : group.items()) {
            if (ty > cy + ch - 18) break;
            item(g, cycle(it.id()), x + 3, ty, mx, my);
            text(g, font.plainSubstrByWidth(it.modId(), SIDE_W - 26), x + 22, ty + 4, it.modId().equals(top) ? 0xFF55DD55 : 0xFFFFFFFF);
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
                g.drawString(font, line, x + 3, ty, 0xFFFFB060, false);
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
            String label = "Prefer " + mod;
            if (font.width(label) > SIDE_W - 12) label = fit(mod, SIDE_W - 12);
            text(g, label, x + 6, ty + 3, 0xFFFFFFFF);
            if (hover) hoverText = wrap("Prefer " + mod + " in Almost Unified");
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

    // ---------------------------------------------------------------- wood matrix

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

    /** Every Compat has no switch for vanilla wood: decor mods already support it. */
    private static boolean canToggle(WoodMatrix.WoodSet wood) {
        return !"minecraft".equals(woodMod(wood));
    }

    private Boolean stagedWood(WoodMatrix.WoodSet wood) {
        Map<String, Boolean> staged = ecWood.get(woodMod(wood));
        return staged == null ? null : staged.get(woodName(wood));
    }

    private boolean woodEnabled(WoodMatrix.WoodSet wood) {
        Boolean staged = stagedWood(wood);
        if (staged != null) return staged;
        Map<String, Boolean> state = payload.everyCompat() == null ? null : payload.everyCompat().woodTypes().get(woodMod(wood));
        return state == null || state.getOrDefault(woodName(wood), true);
    }

    /** Disabling hides a whole wood or mod from tabs and recipes, so it needs a second click on the same target. */
    private boolean confirmDisable(String key, String what) {
        if (key.equals(armedDisable)) {
            armedDisable = null;
            return true;
        }
        armedDisable = key;
        setNote("Click again to disable " + what + ". " + EC_DISABLE_NOTE + ".");
        return false;
    }

    private void stage(Map<String, Map<String, Boolean>> edits, Map<String, Map<String, Boolean>> state,
                       String mod, String name, boolean value) {
        Map<String, Boolean> current = state == null ? null : state.get(mod);
        boolean original = current == null || current.getOrDefault(name, true);
        Map<String, Boolean> map = edits.computeIfAbsent(mod, k -> new LinkedHashMap<>());
        if (value == original) map.remove(name); else map.put(name, value);
        if (map.isEmpty()) edits.remove(mod);
    }

    private void toggleWood(WoodMatrix.WoodSet wood) {
        if (!ecInstalled()) {
            setMessage(false, "Install Every Compat to generate missing wood variants.");
            return;
        }
        if (!canToggle(wood)) {
            setMessage(false, "Every Compat does not generate vanilla wood.");
            return;
        }
        boolean next = !woodEnabled(wood);
        if (!next && !confirmDisable("wood " + wood.woodId(), wood.name() + " in Every Compat")) return;
        armedDisable = null;
        stage(ecWood, payload.everyCompat().woodTypes(), woodMod(wood), woodName(wood), next);
        changed();
        if (next) setMessage(true, "Enabled " + wood.name() + " in Every Compat. Restart MC to take effect.");
        else setNote("Disabled " + wood.name() + " in Every Compat. " + EC_DISABLE_NOTE + "." + syncNote());
    }

    private void toggleDecor(WoodMatrix.DecorMod decor) {
        if (!ecInstalled()) {
            setMessage(false, "Install Every Compat to generate missing wood variants.");
            return;
        }
        Map<String, Boolean> entries = payload.everyCompat().entries().get(decor.modId());
        if (entries == null || entries.isEmpty()) {
            setMessage(false, "Every Compat has no entries for " + decor.name() + " in its config yet.");
            return;
        }
        Map<String, Boolean> staged = ecEntries.getOrDefault(decor.modId(), Map.of());
        // Enable everything first when any entry is off; only a fully enabled mod gets disabled (after a confirm).
        boolean allOn = entries.keySet().stream().allMatch(name -> staged.getOrDefault(name, entries.get(name)));
        if (allOn && !confirmDisable("decor " + decor.modId(), "all " + entries.size() + " Every Compat entries for "
                + decor.name())) return;
        armedDisable = null;
        entries.keySet().forEach(name -> stage(ecEntries, payload.everyCompat().entries(), decor.modId(), name, !allOn));
        changed();
        String what = entries.size() + " Every Compat entries for " + decor.name() + ". ";
        if (allOn) setNote("Disabled " + what + EC_DISABLE_NOTE + "." + syncNote());
        else setMessage(true, "Enabled " + what + "Restart MC to take effect.");
    }

    private static boolean dedicatedServer() {
        return !net.minecraft.client.Minecraft.getInstance().isLocalServer();
    }

    private static String syncNote() {
        return dedicatedServer() ? " Dedicated server: copy the config to every client too." : "";
    }

    private int woodColumns(WoodMatrix matrix) {
        return Math.max(1, Math.min(matrix.decorMods().size(), (cw - WOOD_HEAD_W - 6) / CELL));
    }

    private void renderWood(GuiGraphics g, int mx, int my) {
        WoodMatrix matrix = report.woodMatrix();
        EveryCompatState ec = payload.everyCompat();
        String status = ec == null || !ec.installed() ? "Every Compat: not installed (read-only)"
                : ec.fileExists() ? EC_DISABLE_NOTE
                : "Every Compat: installed, config not generated yet (run once)";
        text(g, fit(status, cw), cx, cy + 1, AMBER);
        if (ec != null && ec.installed() && mx >= cx && mx < cx + cw && my >= cy && my < cy + 10) {
            hoverText = wrap(status + (ec.fileExists() ? "\nClick a wood name or mod to toggle it, then apply and restart." : "")
                    + (dedicatedServer() ? "\nDedicated server: clients need the same config." : ""));
        }
        if (matrix == null || matrix.woodSets().isEmpty() || matrix.decorMods().isEmpty()) {
            text(g, "No wood decor mods found.", cx + 4, cy + 30, 0xFF909090);
            return;
        }
        int cols = woodColumns(matrix);
        woodColumn = Math.max(0, Math.min(woodColumn, matrix.decorMods().size() - cols));
        int headY = cy + 12;
        int top = headY + 14;
        int height = cy + ch - top;
        int max = Math.max(0, matrix.woodSets().size() * CELL - height);
        scroll[3] = Math.max(0, Math.min(scroll[3], max));
        g.fill(cx, headY, cx + WOOD_HEAD_W + cols * CELL + 2, cy + ch, 0x60000000);
        for (int c = 0; c < cols; c++) {
            WoodMatrix.DecorMod decor = matrix.decorMods().get(woodColumn + c);
            int x = cx + WOOD_HEAD_W + c * CELL;
            boolean hover = mx >= x && mx < x + CELL && my >= headY && my < headY + 13;
            g.fill(x, headY, x + CELL - 1, headY + 13, hover ? 0xFF505080 : 0xFF303040);
            String abbr = font.plainSubstrByWidth(decor.modId(), CELL - 2);
            text(g, abbr, x + 1, headY + 3, 0xFFFFE080);
            if (hover) hoverText = wrap(decor.name() + " (" + decor.modId() + ")"
                    + (ecInstalled() ? "\nClick to toggle its Every Compat entries" : ""));
        }
        if (woodColumn > 0) text(g, "<", cx + WOOD_HEAD_W - 8, headY + 3, 0xFFFFFFFF);
        if (woodColumn + cols < matrix.decorMods().size()) text(g, ">", cx + WOOD_HEAD_W + cols * CELL + 3, headY + 3, 0xFFFFFFFF);
        g.enableScissor(cx, top, cx + cw, top + height);
        for (int i = scroll[3] / CELL; i < matrix.woodSets().size(); i++) {
            int y = top + i * CELL - scroll[3];
            if (y > top + height) break;
            WoodMatrix.WoodSet wood = matrix.woodSets().get(i);
            boolean enabled = woodEnabled(wood);
            boolean rowHover = mx >= cx && mx < cx + WOOD_HEAD_W && my >= y && my < y + CELL && my >= top;
            if (rowHover) g.fill(cx, y, cx + WOOD_HEAD_W, y + CELL, 0x40FFFFFF);
            item(g, cycle(wood.plankId()), cx + 1, y + 1, my >= top ? mx : -1, my);
            text(g, font.plainSubstrByWidth(wood.name(), WOOD_HEAD_W - 22), cx + 19, y + 5, enabled ? 0xFFFFFFFF : 0xFF707070);
            Map<String, Integer> row = matrix.coverage().getOrDefault(wood.woodId(), Map.of());
            Boolean stagedWood = stagedWood(wood);
            if (rowHover) hoverText = wrap(!canToggle(wood) ? "Every Compat does not generate vanilla wood."
                    : enabled ? "Click to stop Every Compat from using this wood.\n" + EC_DISABLE_NOTE
                    : "Click to let Every Compat use this wood.");
            for (int c = 0; c < cols; c++) {
                WoodMatrix.DecorMod decor = matrix.decorMods().get(woodColumn + c);
                int count = row.getOrDefault(decor.modId(), 0);
                int x = cx + WOOD_HEAD_W + c * CELL;
                Map<String, Boolean> decorEdits = ecEntries.getOrDefault(decor.modId(), Map.of());
                boolean decorOn = decorEdits.containsValue(true);
                boolean removing = Boolean.FALSE.equals(stagedWood) || decorEdits.containsValue(false);
                boolean adding = Boolean.TRUE.equals(stagedWood) || decorOn;
                int color = count > 0 ? (removing ? 0xFFC06020 : enabled ? 0xFF2E7D32 : 0xFF4A5A4A)
                        : adding && enabled ? 0xFFB08A00
                        : !enabled ? 0xFF404040 : 0xFF8E2424;
                g.fill(x + 1, y + 1, x + CELL - 1, y + CELL - 1, color);
                if (count > 0) text(g, String.valueOf(Math.min(count, 99)), x + 3, y + 5, 0xFFFFFFFF);
                if (mx >= x && mx < x + CELL && my >= y && my < y + CELL && my >= top) {
                    hoverText = wrap(wood.name() + " x " + decor.name() + "\n" + (removing
                            ? "Every Compat disable staged: hides from tabs & recipes on restart"
                            : count > 0 ? count + " blocks present"
                            : adding && enabled ? "Every Compat staged: restart MC to generate"
                            : "Missing"));
                }
            }
        }
        g.disableScissor();
        int lx = cx + WOOD_HEAD_W + cols * CELL + 14;
        if (lx + 96 < cx + cw) {
            int ly = top;
            legend(g, lx, ly, 0xFF2E7D32, "present");
            legend(g, lx, ly + 12, 0xFFB08A00, "EC (restart)");
            legend(g, lx, ly + 24, 0xFF8E2424, "missing");
            legend(g, lx, ly + 36, 0xFF404040, "wood disabled");
            legend(g, lx, ly + 48, 0xFFC06020, "disable staged");
        }
    }

    private void legend(GuiGraphics g, int x, int y, int color, String label) {
        g.fill(x, y, x + 9, y + 9, color);
        text(g, font.plainSubstrByWidth(label, cx + cw - x - 14), x + 12, y + 1, 0xFFC0C0C0);
    }

    private boolean clickWood(double mx, double my) {
        WoodMatrix matrix = report.woodMatrix();
        if (matrix == null || matrix.decorMods().isEmpty()) return false;
        int cols = woodColumns(matrix);
        woodColumn = Math.max(0, Math.min(woodColumn, matrix.decorMods().size() - cols));
        int headY = cy + 12;
        int top = headY + 14;
        if (my >= headY && my < headY + 13 && mx >= cx + WOOD_HEAD_W) {
            int c = (int) ((mx - cx - WOOD_HEAD_W) / CELL);
            if (c >= 0 && c < cols) { toggleDecor(matrix.decorMods().get(woodColumn + c)); return true; }
            if (c >= cols) { woodColumn++; return true; }
        }
        if (my >= headY && my < headY + 13 && mx >= cx + WOOD_HEAD_W - 10 && mx < cx + WOOD_HEAD_W) {
            woodColumn--;
            return true;
        }
        if (my >= top && my < cy + ch && mx >= cx && mx < cx + WOOD_HEAD_W) {
            int i = (int) ((my - top + scroll[3]) / CELL);
            if (i >= 0 && i < matrix.woodSets().size()) { toggleWood(matrix.woodSets().get(i)); return true; }
        }
        return false;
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
                {"EC toggles", String.valueOf(ecCount())},
                {"AU priority", auPriorities == null ? "unchanged" : String.join(", ", auPriorities)},
        };
        g.fill(cx, cy, cx + cw / 2 - 2, cy + ch, 0x60000000);
        text(g, "Staged changes", x + 2, y, 0xFFFFE080);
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
                g.drawString(font, line, x + 2, y, 0xFFFFB060, false);
                y += 10;
            }
            y += 2;
        }
        if (restartRequired) {
            g.fill(cx + 2, y, cx + cw / 2 - 4, y + 22, 0xFF6B4A00);
            text(g, "Restart required", x + 4, y + 2, 0xFFFFFFFF);
            text(g, fit("Restart to load config changes.", w - 4), x + 4, y + 12, 0xFFFFE0A0);
            y += 26;
        }
        if (message != null) {
            for (FormattedCharSequence line : font.split(Component.literal(message), w - 2)) {
                if (y > cy + ch - 10) break;
                g.drawString(font, line, x + 2, y, messageColor, false);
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
                text(g, "Collisions: tick a recipe to disable it. Duplicates: tick to share one tag.", cx, cy + 1, 0xFFB0B0B0);
                renderList(g, conflictRows(), mx, my);
                renderConflictSide(g, mx, my);
            }
            case 3 -> renderWood(g, mx, my);
            case 4 -> renderDraft(g);
            default -> {}
        }
        if (tab == 1) text(g, "Tick to rewrite the hardcoded item to its tag. Click a row to preview.", cx, cy + 1, 0xFFB0B0B0);
        int by = py + ph - 17;
        String status = stagedCount() + " staged";
        if (busy) status += " - waiting for server...";
        else if (restartRequired) status += " - RESTART REQUIRED";
        int statusW = pw - 230;
        text(g, font.plainSubstrByWidth(status, statusW), px + 8, by, restartRequired ? 0xFFFFD060 : 0xFFE0E0E0);
        if (message != null && tab != 4 && statusW > font.width(status) + 20) {
            String msg = fit(message, statusW - font.width(status) - 12);
            text(g, msg, px + 8 + font.width(status) + 8, by, messageColor);
            if (mx >= px + 8 && mx < px + 8 + statusW && my >= by - 4 && my < by + 12 && hoverText == null) hoverText = wrap(message);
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
            setMessage(false, "Unsaved staged edits. Press Esc again to discard them, or use Save Draft.");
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
        if (tab == 3 && (hasShiftDown() || scrollX != 0)) {
            woodColumn -= (int) Math.signum(scrollY != 0 ? scrollY : -scrollX);
            return true;
        }
        if (tab <= 3) {
            scroll[tab] -= (int) (scrollY * ROW * 2);
            if (scroll[tab] < 0) scroll[tab] = 0;
            return true;
        }
        return super.mouseScrolled(mx, my, scrollX, scrollY);
    }
}
