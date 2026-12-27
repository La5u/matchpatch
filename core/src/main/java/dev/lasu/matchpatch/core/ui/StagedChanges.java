package dev.lasu.matchpatch.core.ui;

import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.DuplicateGroup;
import dev.lasu.matchpatch.core.analyze.HardcodedRecipeFinding;
import dev.lasu.matchpatch.core.config.AlmostUnifiedConfig;
import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.RecipeGridInfo;
import dev.lasu.matchpatch.core.server.PersistentPackApplier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Everything that the next apply would leave active. An apply replaces the previous plan, so this starts from the
 * applied plan and keeps fixes that the live report no longer lists.
 */
final class StagedChanges {
    private static final String SLOT = "Slot ";

    record RewriteKey(String recipe, String item, Integer slot, Boolean fluidOutput) {
        RewriteKey(String recipe, String item, Integer slot) {
            this(recipe, item, slot, null);
        }

        static RewriteKey of(PatchPlan.RecipeRewrite rewrite) {
            var fluid = rewrite.fluid();
            if (fluid != null) return new RewriteKey(rewrite.recipeId(), null, fluid.slot(), fluid.output());
            return new RewriteKey(rewrite.recipeId(), rewrite.slotIndex() == null && rewrite.hasInput()
                    ? rewrite.fromItem() : null, rewrite.slotIndex());
        }
    }

    /** One removable line on the Draft tab. The icon is an item ID, a #tag or null. The recipe is null for other changes. */
    record Entry(String icon, String text, Runnable remove, String recipe, PatchPlan.FluidEdit fluid) {
        Entry(String icon, String text, Runnable remove, String recipe) {
            this(icon, text, remove, recipe, null);
        }

        Entry(String icon, String text, Runnable remove) {
            this(icon, text, remove, null);
        }
    }

    private final Map<String, Set<String>> tags = new LinkedHashMap<>();
    private final Map<RewriteKey, PatchPlan.RecipeRewrite> rewrites = new LinkedHashMap<>();
    /** Tag members taken out by hand. A rewrite must not add them again. */
    private final Map<String, Set<String>> declined = new LinkedHashMap<>();
    private final Set<String> removals = new LinkedHashSet<>();
    private final List<PatchPlan.CustomConversion> conversions = new ArrayList<>();
    private final Map<String, Map<String, Boolean>> woodTypes = new LinkedHashMap<>();
    private final Map<String, Map<String, Boolean>> entries = new LinkedHashMap<>();
    private List<String> modPriorities;
    private List<String> ignoredTags;
    private String format = "datapack";
    private OpenUiPayload payload;
    /**
     * The tag members that a suggested rewrite needs. Kept after an Apply, because the report no longer lists the
     * rewritten recipe then, but Ctrl+Z can still bring its rewrite back.
     */
    private final Map<RewriteKey, PatchPlan.TagAddition> implied = new LinkedHashMap<>();
    /** The active patch that the staged plan started from. A companion save refreshes the payload but not this. */
    private String revision;

    /** A copy of everything staged. Two snapshots are equal when applying them would do the same. */
    record Snapshot(Map<String, Set<String>> tags, Map<String, Set<String>> declined, Map<RewriteKey, PatchPlan.RecipeRewrite> rewrites,
                    Set<String> removals, Set<PatchPlan.CustomConversion> conversions, String format,
                    Companions companions) {
        boolean samePlan(Snapshot other) {
            return tags.equals(other.tags) && declined.equals(other.declined) && rewrites.equals(other.rewrites) && removals.equals(other.removals)
                    && conversions.equals(other.conversions) && format.equals(other.format);
        }

        Snapshot with(Companions next) {
            return new Snapshot(tags, declined, rewrites, removals, conversions, format, next);
        }

        /** Undo steps mostly differ in one part, so they share the others. */
        Snapshot sharing(Snapshot other) {
            return new Snapshot(tags.equals(other.tags) ? other.tags : tags,
                    declined.equals(other.declined) ? other.declined : declined,
                    rewrites.equals(other.rewrites) ? other.rewrites : rewrites,
                    removals.equals(other.removals) ? other.removals : removals,
                    conversions.equals(other.conversions) ? other.conversions : conversions, format,
                    companions.equals(other.companions) ? other.companions : companions);
        }
    }

    record Companions(Map<String, Map<String, Boolean>> woodTypes, Map<String, Map<String, Boolean>> entries,
                      List<String> modPriorities, List<String> ignoredTags) {}

    Snapshot snapshot() {
        var woodCopy = new LinkedHashMap<String, Map<String, Boolean>>();
        copy(woodTypes, woodCopy);
        var entryCopy = new LinkedHashMap<String, Map<String, Boolean>>();
        copy(entries, entryCopy);
        return new Snapshot(copy(tags), copy(declined), new LinkedHashMap<>(rewrites), new LinkedHashSet<>(removals),
                new LinkedHashSet<>(conversions), format, new Companions(woodCopy, entryCopy, modPriorities, ignoredTags));
    }

    void restore(Snapshot snapshot) {
        tags.clear();
        tags.putAll(copy(snapshot.tags()));
        declined.clear();
        declined.putAll(copy(snapshot.declined()));
        rewrites.clear();
        rewrites.putAll(snapshot.rewrites());
        removals.clear();
        removals.addAll(snapshot.removals());
        conversions.clear();
        conversions.addAll(snapshot.conversions());
        format = snapshot.format();
        clearCompanions();
        copy(snapshot.companions().woodTypes(), woodTypes);
        copy(snapshot.companions().entries(), entries);
        modPriorities = snapshot.companions().modPriorities();
        ignoredTags = snapshot.companions().ignoredTags();
        dropSavedCompanions();
    }

    void load(OpenUiPayload next) {
        payload = next;
        rememberImplied();
        revision = next.revision();
        var draft = next.draft();
        loadPlan(draft != null && draft.plan() != null ? draft.plan() : next.applyState().plan());
        clearCompanions();
        if (draft != null) {
            copy(draft.everyCompatEdits().woodTypeToggles(), woodTypes);
            copy(draft.everyCompatEdits().entryToggles(), entries);
            modPriorities = draft.almostUnifiedEdits().modPriorities();
            ignoredTags = draft.almostUnifiedEdits().ignoredTags();
            dropSavedCompanions();
        }
        format = "kubejs".equals(next.packFormat()) ? "kubejs" : "datapack";
    }

    boolean matchesActivePatch() {
        var active = new StagedChanges();
        active.payload = payload;
        active.implied.putAll(implied);
        active.loadPlan(payload.applyState().plan());
        String applied = payload.applyState().format();
        return active.plan().equals(plan()) && (applied == null || applied.equals(format));
    }

    /** Whether the saved draft was made while another patch was active, so applying it could bring old fixes back. */
    boolean draftOutdated() {
        var draft = payload.draft();
        return draft != null && draft.plan() != null && draft.base() != null
                && !draft.base().equals(DraftState.baseOf(payload.applyState().plan())) && !matchesActivePatch();
    }

    /** Keeps the staged plan. Staged companion settings go away once the server saved them or already has them. */
    void companionsAnswered(OpenUiPayload next, boolean saved) {
        payload = next;
        rememberImplied();
        if (saved) {
            clearCompanions();
            return;
        }
        dropSavedCompanions();
    }

    private void rememberImplied() {
        var groups = new LinkedHashMap<String, DuplicateGroup>();
        payload.report().duplicateGroups().forEach(group -> groups.put(group.id(), group));
        for (HardcodedRecipeFinding finding : payload.report().hardcodedRecipes()) {
            DuplicateGroup group = finding.duplicateGroupId() == null ? null : groups.get(finding.duplicateGroupId());
            if (group != null) {
                implied.put(new RewriteKey(finding.recipeId(), finding.hardcodedItem(), null),
                        new PatchPlan.TagAddition(plainTag(finding.suggestedTag()), itemIds(group)));
            }
        }
    }

    private void dropSavedCompanions() {
        dropSaved(woodTypes, payload.everyCompat().woodTypes());
        dropSaved(entries, payload.everyCompat().entries());
        if (payload.almostUnified().modPriorities().equals(modPriorities)) modPriorities = null;
        if (payload.almostUnified().ignoredTags().equals(ignoredTags)) ignoredTags = null;
    }

    private static void dropSaved(Map<String, Map<String, Boolean>> staged, Map<String, Map<String, Boolean>> saved) {
        staged.forEach((mod, values) -> values.entrySet().removeIf(entry ->
                saved.getOrDefault(mod, Map.of()).getOrDefault(entry.getKey(), true).equals(entry.getValue())));
        staged.values().removeIf(Map::isEmpty);
    }

    void revision(String next) {
        revision = next;
    }

    private void clearCompanions() {
        woodTypes.clear();
        entries.clear();
        modPriorities = null;
        ignoredTags = null;
    }

    private void loadPlan(PatchPlan plan) {
        tags.clear();
        declined.clear();
        rewrites.clear();
        removals.clear();
        conversions.clear();
        if (plan == null) {
            return;
        }
        plan.tagAdditions().forEach(addition -> setTag(addition.tag(), addition.items(), true));
        plan.recipeRewrites().forEach(rewrite ->
                rewrites.put(RewriteKey.of(rewrite), rewrite));
        // A saved plan already lists every tag member it needs, so a missing one was taken out.
        implied.forEach((key, addition) -> {
            if (rewrites.containsKey(key)) decline(addition.tag(), addition.items().stream()
                    .filter(item -> !hasTag(addition.tag(), List.of(item))).toList());
        });
        removals.addAll(plan.recipeRemovals());
        conversions.addAll(plan.customConversions());
    }

    private static Map<String, Set<String>> copy(Map<String, Set<String>> from) {
        var result = new LinkedHashMap<String, Set<String>>();
        from.forEach((tag, items) -> result.put(tag, new LinkedHashSet<>(items)));
        return result;
    }

    private void decline(String tag, Collection<String> items) {
        for (var addition : implied.values()) {
            if (!addition.tag().equals(tag)) continue;
            var members = addition.items().stream().filter(items::contains).toList();
            if (!members.isEmpty()) declined.computeIfAbsent(tag, key -> new LinkedHashSet<>()).addAll(members);
        }
    }

    private static void copy(Map<String, Map<String, Boolean>> from, Map<String, Map<String, Boolean>> to) {
        from.forEach((mod, values) -> to.put(mod, new LinkedHashMap<>(values)));
    }

    static String plainTag(String tag) {
        return tag.startsWith("#") ? tag.substring(1) : tag;
    }

    boolean hasTag(String tag, Collection<String> items) {
        Set<String> members = tags.get(plainTag(tag));
        return members != null && members.containsAll(items);
    }

    void setTag(String tag, Collection<String> items, boolean staged) {
        String id = plainTag(tag);
        if (staged) {
            tags.computeIfAbsent(id, key -> new LinkedHashSet<>()).addAll(items);
            if (declined.containsKey(id)) {
                declined.get(id).removeAll(Set.copyOf(items));
                if (declined.get(id).isEmpty()) declined.remove(id);
            }
        } else if (tags.containsKey(id)) {
            PatchPlan active = payload.applyState().plan();
            if (active != null) {
                active.tagAdditions().stream().filter(addition -> addition.tag().equals(id)).forEach(addition ->
                        decline(id, addition.items().stream().filter(items::contains).toList()));
            }
            tags.get(id).removeAll(Set.copyOf(items));
            if (tags.get(id).isEmpty()) tags.remove(id);
        }
    }

    static List<String> itemIds(DuplicateGroup group) {
        return group.items().stream().map(DuplicateGroup.Item::id).toList();
    }

    boolean hasRewrite(HardcodedRecipeFinding finding) {
        return rewrites.containsKey(new RewriteKey(finding.recipeId(), finding.hardcodedItem(), null));
    }

    void setRewrite(HardcodedRecipeFinding finding, boolean staged) {
        var key = new RewriteKey(finding.recipeId(), finding.hardcodedItem(), null);
        if (staged) {
            if (rewrites.containsKey(key)) return;
            declined.remove(plainTag(finding.suggestedTag()));
            rewrites.put(key, new PatchPlan.RecipeRewrite(finding.recipeId(), finding.hardcodedItem(),
                    plainTag(finding.suggestedTag()), null));
        } else {
            rewrites.remove(key);
        }
    }

    /** Returns the recipe-wide ingredient replacement, if staged. */
    String replacement(String recipe, String item) {
        var rewrite = rewrites.get(new RewriteKey(recipe, item, null));
        return rewrite == null ? null : rewrite.replacement();
    }

    String slotReplacement(String recipe, int slot) {
        var rewrite = rewrites.get(new RewriteKey(recipe, null, slot));
        return rewrite == null ? null : rewrite.replacement();
    }

    void setSlot(String recipe, int slot, String original, String target) {
        var key = new RewriteKey(recipe, null, slot);
        if (target == null) {
            rewrites.remove(key);
        } else {
            var previous = rewrites.get(key);
            rewrites.put(key, new PatchPlan.RecipeRewrite(recipe, previous == null ? original : previous.fromItem(), target,
                    previous == null ? null : previous.outputCountOverride(), slot));
        }
    }

    PatchPlan.FluidEdit fluidEdit(String recipe, RecipeFluids.Stack stack) {
        var rewrite = rewrites.get(new RewriteKey(recipe, null, stack.slot(), stack.output()));
        return rewrite == null ? null : rewrite.fluid();
    }

    void setFluid(String recipe, RecipeFluids.Stack original, String target, long amount) {
        var key = new RewriteKey(recipe, null, original.slot(), original.output());
        if (target == null || (original.selector().equals(target) && original.amount() == amount)) {
            rewrites.remove(key);
        } else {
            if (!original.editable()) throw new IllegalArgumentException("Read-only fluid");
            rewrites.put(key, new PatchPlan.RecipeRewrite(recipe, new PatchPlan.FluidEdit(original, target, amount)));
        }
    }

    int outputCount(String recipe, int original) {
        int count = original;
        for (var rewrite : rewrites.values()) {
            if (recipe.equals(rewrite.recipeId()) && rewrite.outputCountOverride() != null) {
                count = rewrite.outputCountOverride();
            }
        }
        return count;
    }

    void setOutputCount(String recipe, Integer count) {
        rewrites.remove(new RewriteKey(recipe, null, null));
        rewrites.replaceAll((key, rewrite) -> recipe.equals(key.recipe()) && rewrite.outputCountOverride() != null
                ? new PatchPlan.RecipeRewrite(recipe, rewrite.fromItem(), rewrite.toTag(), null, rewrite.slotIndex())
                : rewrite);
        if (count != null) {
            rewrites.put(new RewriteKey(recipe, null, null), new PatchPlan.RecipeRewrite(recipe, null, null, count));
        }
    }

    /** Whether the draft changes this recipe in any way (inputs, output count or removal). */
    boolean touches(String recipe) {
        return removals.contains(recipe) || rewrites.keySet().stream().anyMatch(key -> recipe.equals(key.recipe()));
    }

    /** Drops every staged change to one recipe, so the next Apply restores the mod's original. */
    void revert(String recipe) {
        rewrites.keySet().removeIf(key -> recipe.equals(key.recipe()));
        removals.remove(recipe);
    }

    boolean isRemoved(String recipe) {
        return removals.contains(recipe);
    }

    void setRemoved(String recipe, boolean staged) {
        if (staged) removals.add(recipe);
        else removals.remove(recipe);
    }

    boolean woodEnabled(String mod, String wood) {
        return enabled(woodTypes, payload.everyCompat().woodTypes(), mod, wood);
    }

    boolean entryEnabled(String mod, String entry) {
        return enabled(entries, payload.everyCompat().entries(), mod, entry);
    }

    void setWood(String mod, String wood, boolean enabled) {
        set(woodTypes, payload.everyCompat().woodTypes(), mod, wood, enabled);
    }

    void setEntry(String mod, String entry, boolean enabled) {
        set(entries, payload.everyCompat().entries(), mod, entry, enabled);
    }

    /** Every Compat enables everything that its config does not mention. */
    private static boolean enabled(Map<String, Map<String, Boolean>> staged, Map<String, Map<String, Boolean>> saved,
                                   String mod, String name) {
        boolean current = saved.getOrDefault(mod, Map.of()).getOrDefault(name, true);
        return staged.getOrDefault(mod, Map.of()).getOrDefault(name, current);
    }

    private static void set(Map<String, Map<String, Boolean>> staged, Map<String, Map<String, Boolean>> saved,
                            String mod, String name, boolean enabled) {
        if (saved.getOrDefault(mod, Map.of()).getOrDefault(name, true) != enabled) {
            staged.computeIfAbsent(mod, key -> new LinkedHashMap<>()).put(name, enabled);
        } else {
            unstage(staged, mod, name);
        }
    }

    private static void unstage(Map<String, Map<String, Boolean>> staged, String mod, String name) {
        if (staged.containsKey(mod)) {
            staged.get(mod).remove(name);
            if (staged.get(mod).isEmpty()) staged.remove(mod);
        }
    }

    private List<String> priorities() {
        return modPriorities == null ? payload.almostUnified().modPriorities() : modPriorities;
    }

    /** Returns the mod whose item Almost Unified would pick for the group, or null when none is listed. */
    String preferredMod(DuplicateGroup group) {
        Set<String> mods = new LinkedHashSet<>();
        group.items().forEach(item -> mods.add(item.modId()));
        return priorities().stream().filter(mods::contains).findFirst().orElse(null);
    }

    boolean prioritiesStaged() {
        return modPriorities != null;
    }

    /**
     * Puts the mod right after "minecraft", which always stays first so vanilla items are never replaced pack-wide.
     * Returns false when the group still picks another mod, i.e. it contains a vanilla item.
     */
    boolean prefer(DuplicateGroup group, String mod) {
        var order = AlmostUnifiedConfig.preferMod(priorities(), mod);
        modPriorities = order.equals(payload.almostUnified().modPriorities()) ? null : List.copyOf(order);
        return mod.equals(preferredMod(group));
    }

    String format() {
        return format;
    }

    void toggleFormat() {
        format = format.equals("datapack") ? "kubejs" : "datapack";
    }

    PatchPlan plan() {
        AuditReport report = payload.report();
        var additions = new LinkedHashMap<String, Set<String>>();
        tags.forEach((tag, items) -> additions.put(tag, new LinkedHashSet<>(items)));
        implied.forEach((key, addition) -> {
            // These rewrites use a tag that only works once the duplicate items are in it.
            if (("#" + addition.tag()).equals(replacement(key.recipe(), key.item())) && !isRemoved(key.recipe())) {
                additions.computeIfAbsent(addition.tag(), tag -> new LinkedHashSet<>()).addAll(addition.items().stream()
                        .filter(item -> !declined.getOrDefault(addition.tag(), Set.of()).contains(item)).toList());
            }
        });
        additions.values().removeIf(Set::isEmpty);
        return new PatchPlan(report.mcVersion(), report.loader(), PersistentPackApplier.PACK_NAME,
                additions.entrySet().stream()
                        .map(entry -> new PatchPlan.TagAddition(entry.getKey(), List.copyOf(entry.getValue()))).toList(),
                rewrites.values().stream().filter(rewrite -> !isRemoved(rewrite.recipeId())).toList(),
                conversions, List.copyOf(removals));
    }

    ActionRequest request(ActionType type, String projectName) {
        return new ActionRequest(type, plan(), new EveryCompatEdits(woodTypes, entries),
                new AlmostUnifiedEdits(modPriorities, ignoredTags), format, projectName, revision);
    }

    int tagCount() {
        return plan().tagAdditions().stream().mapToInt(addition -> addition.items().size()).sum();
    }

    int rewriteCount() {
        return (int) rewrites.values().stream().filter(rewrite -> !isRemoved(rewrite.recipeId())).count();
    }

    int removalCount() {
        return removals.size();
    }

    int conversionCount() {
        return conversions.size();
    }

    int everyCompatCount() {
        return woodTypes.values().stream().mapToInt(Map::size).sum() + entries.values().stream().mapToInt(Map::size).sum();
    }

    /** True when any staged Every Compat toggle turns something off, which hides it from tabs and recipes. */
    boolean disablesEveryCompat() {
        return woodTypes.values().stream().anyMatch(values -> values.containsValue(false))
                || entries.values().stream().anyMatch(values -> values.containsValue(false));
    }

    int almostUnifiedCount() {
        return (modPriorities == null ? 0 : 1) + (ignoredTags == null ? 0 : 1);
    }

    int total() {
        return tagCount() + rewriteCount() + removalCount() + conversionCount() + everyCompatCount() + almostUnifiedCount();
    }

    /** Details list the entries that one row stands for. */
    record Change(String label, String before, String after, List<String> details) {
        Change(String label, String before, String after) {
            this(label, before, after, List.of());
        }
    }
    record Review(List<Change> changes, int directRecipes, int tagRecipes) {}

    /** Compare the two plans, including fixes dropped from the draft and automatically staged duplicate tags. */
    Review review(Map<String, RecipeGridInfo> grids) {
        var before = new StagedChanges();
        before.loadPlan(payload.applyState().plan());
        var after = new StagedChanges();
        after.loadPlan(plan());
        var changes = new ArrayList<Change>();
        var changedTags = new LinkedHashSet<String>();
        for (String tag : union(before.tags.keySet(), after.tags.keySet())) {
            var oldItems = before.tags.getOrDefault(tag, Set.of());
            var newItems = after.tags.getOrDefault(tag, Set.of());
            var details = new ArrayList<String>();
            oldItems.stream().filter(item -> !newItems.contains(item)).forEach(item -> details.add("- " + item));
            int removed = details.size();
            newItems.stream().filter(item -> !oldItems.contains(item)).forEach(item -> details.add("+ " + item));
            int added = details.size() - removed;
            if (details.isEmpty()) continue;
            changedTags.add("#" + tag);
            if (details.size() == 1) {
                changes.add(new Change("#" + tag + " / " + details.get(0).substring(2),
                        added == 0 ? "Added by patch" : NO_PATCH, added == 0 ? NO_PATCH : "Added by patch"));
            } else {
                changes.add(new Change("#" + tag, tagState(oldItems), tagState(newItems)
                        + (added > 0 && removed > 0 ? " (+" + added + ", -" + removed + ")" : ""), List.copyOf(details)));
            }
        }

        String fluidUnit = RecipeFluids.createUnit(payload.report().loader());
        var oldRecipes = before.recipeEdits(grids, fluidUnit);
        var newRecipes = after.recipeEdits(grids, fluidUnit);
        var direct = new LinkedHashSet<String>();
        for (String id : union(oldRecipes.keySet(), newRecipes.keySet())) {
            var oldEdits = oldRecipes.getOrDefault(id, Map.of());
            var newEdits = newRecipes.getOrDefault(id, Map.of());
            if (oldEdits.equals(newEdits) && before.isRemoved(id) == after.isRemoved(id)) continue;
            int start = changes.size();
            if (before.isRemoved(id) != after.isRemoved(id)) {
                direct.add(id);
                changes.add(new Change(id, before.isRemoved(id) ? "Disabled" : "Enabled",
                        after.isRemoved(id) ? "Disabled" : "Enabled"));
                if (after.isRemoved(id)) continue;
            }
            // Slots that change the same way share one row.
            var fields = new LinkedHashMap<Change, List<String>>();
            for (String field : union(oldEdits.keySet(), newEdits.keySet())) {
                Edit oldEdit = oldEdits.get(field);
                Edit newEdit = newEdits.get(field);
                String from = oldEdit == null ? newEdit.original() : oldEdit.value();
                String to = newEdit == null ? oldEdit.original() : newEdit.value();
                if (from.equals(to)) continue;
                boolean slot = field.startsWith(SLOT);
                fields.computeIfAbsent(new Change(slot ? SLOT : field, from, to), key -> new ArrayList<>())
                        .add(slot ? field.substring(SLOT.length()) : field);
            }
            fields.forEach((change, names) -> {
                String field = !change.label().equals(SLOT) ? change.label() : names.size() == 1 ? SLOT + names.get(0)
                        : "Slots " + names.stream().sorted(Comparator.comparingInt(Integer::parseInt))
                                .collect(Collectors.joining(", "));
                var details = field.startsWith("Fluid ") ? List.of(change.before() + " -> " + change.after()) : List.<String>of();
                changes.add(new Change(id + " / " + field, change.before(), change.after(), details));
            });
            if (changes.size() > start) direct.add(id);
        }
        int tagRecipes = 0;
        if (!changedTags.isEmpty()) {
            for (var grid : grids.values()) {
                // A direct edit already counts once, even when several changed tags occur in the same grid.
                if (!direct.contains(grid.recipeId()) && !after.isRemoved(grid.recipeId())
                        && after.referencesTag(grid, changedTags, newRecipes.containsKey(grid.recipeId()))) tagRecipes++;
            }
        }
        reviewToggles(changes, "Wood", woodTypes, payload.everyCompat().woodTypes());
        reviewToggles(changes, "Blocks", entries, payload.everyCompat().entries());
        var au = payload.almostUnified();
        reviewList(changes, "Mod priority", au.modPriorities(), modPriorities);
        reviewList(changes, "Ignored tags", au.ignoredTags(), ignoredTags);
        if (payload.applyState().format() != null && !format.equals(payload.applyState().format())) {
            changes.add(new Change("Format", payload.applyState().format(), format));
        }
        return new Review(List.copyOf(changes), direct.size(), tagRecipes);
    }

    static final String NO_PATCH = "No patch";

    private static String tagState(Set<String> items) {
        return items.isEmpty() ? NO_PATCH : items.size() + " added";
    }

    private static <T> Set<T> union(Collection<T> left, Collection<T> right) {
        var result = new LinkedHashSet<>(left);
        result.addAll(right);
        return result;
    }

    private record Edit(String original, String value) {}

    private Map<String, Map<String, Edit>> recipeEdits(Map<String, RecipeGridInfo> grids, String fluidUnit) {
        var result = new LinkedHashMap<String, Map<String, Edit>>();
        removals.forEach(id -> result.put(id, new LinkedHashMap<>()));
        for (var rewrite : rewrites.values()) {
            String id = rewrite.recipeId();
            if (isRemoved(id)) continue;
            var fields = result.computeIfAbsent(id, key -> new LinkedHashMap<>());
            var grid = grids.get(id);
            if (rewrite.fluid() != null) {
                var fluid = rewrite.fluid();
                fields.put(fluid.label(), new Edit(fluid.originalAmount() + " " + fluidUnit + " · " + fluid.from(),
                        fluid.amount() + " " + fluidUnit + " · " + fluid.to()));
                continue;
            }
            // Show effective slot values for the same source grid on both sides. A slot edit wins over a
            // recipe-wide replacement. Preserve selectors outside the 3x3 preview for machine recipes.
            if (rewrite.hasInput() && (grid == null || (rewrite.slotIndex() == null
                    && grid.slots3x3().stream().noneMatch(slot -> slot.contains(rewrite.fromItem()))))) {
                String original = rewrite.fromItem() == null || rewrite.fromItem().isBlank() ? "Empty" : rewrite.fromItem();
                String field = rewrite.slotIndex() == null ? "Input " + original : SLOT + (rewrite.slotIndex() + 1);
                fields.put(field, new Edit(original, rewrite.replacement()));
            }
            if (rewrite.outputCountOverride() != null) {
                fields.put("Output", new Edit(grid == null ? "Original" : "x" + grid.outputCount(),
                        "x" + rewrite.outputCountOverride()));
            }
        }
        result.forEach((id, fields) -> {
            var grid = grids.get(id);
            if (grid == null || isRemoved(id)) return;
            for (int i = 0; i < grid.slots3x3().size(); i++) {
                List<String> original = grid.slots3x3().get(i);
                List<String> edited = editedSlot(grid, i);
                if (!edited.equals(original)) {
                    fields.put(SLOT + (i + 1), new Edit(original.isEmpty() ? "Empty" : String.join(" or ", original),
                            String.join(" or ", edited)));
                }
            }
        });
        for (var conversion : conversions) {
            result.computeIfAbsent(conversion.id(), key -> new LinkedHashMap<>()).put("Conversion",
                    new Edit("No conversion", conversion.inputItem() + " -> " + conversion.outputItem()
                            + " x" + conversion.outputCount()));
        }
        return result;
    }

    private List<String> editedSlot(RecipeGridInfo grid, int slot) {
        String exact = slotReplacement(grid.recipeId(), slot);
        if (exact != null) return List.of(exact);
        var original = grid.slots3x3().get(slot);
        if (original.isEmpty() || rewrites.isEmpty()) return original;
        var result = new LinkedHashSet<String>();
        for (String input : original) {
            String target = replacement(grid.recipeId(), input);
            result.add(target == null ? input : target);
        }
        return List.copyOf(result);
    }

    private boolean referencesTag(RecipeGridInfo grid, Set<String> changedTags, boolean edited) {
        for (int i = 0; i < grid.slots3x3().size(); i++) {
            var slot = edited ? editedSlot(grid, i) : grid.slots3x3().get(i);
            for (String input : slot) {
                if (changedTags.contains(input)) return true;
            }
        }
        return false;
    }

    private static void reviewToggles(List<Change> changes, String kind, Map<String, Map<String, Boolean>> edits,
                                      Map<String, Map<String, Boolean>> saved) {
        edits.forEach((mod, toggles) -> toggles.forEach((name, enabled) -> {
            boolean current = saved.getOrDefault(mod, Map.of()).getOrDefault(name, true);
            if (current != enabled) changes.add(new Change(kind + " " + mod + ":" + name,
                    current ? "Enabled" : "Disabled", enabled ? "Enabled" : "Disabled"));
        }));
    }

    private static void reviewList(List<Change> changes, String label, List<String> current, List<String> edited) {
        if (edited != null && !edited.equals(current)) {
            changes.add(new Change(label, current.isEmpty() ? "None" : String.join(", ", current),
                    edited.isEmpty() ? "None" : String.join(", ", edited)));
        }
    }

    List<Entry> entries() {
        var result = new ArrayList<Entry>();
        tags.forEach((tag, items) -> items.forEach(item -> result.add(new Entry(item, "#" + tag + " + " + item,
                () -> {
                    setTag(tag, List.of(item), false);
                    decline(tag, List.of(item));
                }))));
        rewrites.forEach((key, rewrite) -> {
            if (rewrite.fluid() != null) {
                var fluid = rewrite.fluid();
                String unit = RecipeFluids.createUnit(payload.report().loader());
                String text = key.recipe() + " / " + fluid.label() + " · " + fluid.from() + " " + fluid.originalAmount()
                        + " " + unit + " -> " + fluid.to() + " " + fluid.amount() + " " + unit;
                result.add(new Entry(payload.diagnostics().fluids().icon(fluid.to()), text,
                        () -> rewrites.remove(key), key.recipe(), fluid));
                return;
            }
            String slot = key.slot() == null ? "" : " slot " + (key.slot() + 1);
            String input = rewrite.hasInput() ? (rewrite.fromItem() == null ? "Empty" : rewrite.fromItem())
                    + " -> " + rewrite.replacement() : "";
            String count = rewrite.outputCountOverride() == null ? "" : "Output x" + rewrite.outputCountOverride();
            String details = input.isEmpty() ? count : count.isEmpty() ? input : input + ", " + count;
            result.add(new Entry(rewrite.fromItem(), key.recipe() + slot + ": " + details, () -> rewrites.remove(key), key.recipe()));
        });
        removals.forEach(recipe -> result.add(new Entry(null, "Disable " + recipe, () -> removals.remove(recipe), recipe)));
        conversions.forEach(conversion -> result.add(new Entry(conversion.outputItem(), "Convert "
                + conversion.inputItem() + " -> " + conversion.outputItem(), () -> conversions.remove(conversion))));
        woodTypes.forEach((mod, values) -> values.forEach((name, enabled) -> result.add(new Entry(null,
                (enabled ? "Enable" : "Disable") + " wood " + mod + ":" + name, () -> unstage(woodTypes, mod, name)))));
        entries.forEach((mod, values) -> values.forEach((name, enabled) -> result.add(new Entry(null,
                (enabled ? "Enable" : "Disable") + " blocks " + mod + ":" + name, () -> unstage(entries, mod, name)))));
        if (modPriorities != null) {
            result.add(new Entry(null, "Mod priority: " + String.join(", ", modPriorities), () -> modPriorities = null));
        }
        if (ignoredTags != null) {
            result.add(new Entry(null, "Ignored tags: " + String.join(", ", ignoredTags), () -> ignoredTags = null));
        }
        return result;
    }
}
