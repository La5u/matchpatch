package dev.lasu.matchpatch.forge.client;

import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.DuplicateGroup;
import dev.lasu.matchpatch.core.analyze.HardcodedRecipeFinding;
import dev.lasu.matchpatch.core.config.AlmostUnifiedConfig;
import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.server.PersistentPackApplier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything that the next apply would leave active. An apply replaces the previous plan, so this starts from the
 * applied plan and keeps fixes that the live report no longer lists.
 */
final class StagedChanges {
    private record RewriteKey(String recipe, String item) {}

    /** One removable line on the Draft tab. The icon is an item ID, a #tag or null. */
    record Entry(String icon, String text, Runnable remove) {}

    private final Map<String, Set<String>> tags = new LinkedHashMap<>();
    private final Map<RewriteKey, PatchPlan.RecipeRewrite> rewrites = new LinkedHashMap<>();
    private final Set<String> removals = new LinkedHashSet<>();
    private final List<PatchPlan.CustomConversion> conversions = new ArrayList<>();
    private final Map<String, Map<String, Boolean>> woodTypes = new LinkedHashMap<>();
    private final Map<String, Map<String, Boolean>> entries = new LinkedHashMap<>();
    private List<String> modPriorities;
    private List<String> ignoredTags;
    private String format = "datapack";
    private OpenUiPayload payload;

    void load(OpenUiPayload next) {
        payload = next;
        var draft = next.draft();
        loadPlan(draft != null && draft.plan() != null ? draft.plan() : next.applyState().plan());
        clearCompanions();
        if (draft != null) {
            copy(draft.everyCompatEdits().woodTypeToggles(), woodTypes);
            copy(draft.everyCompatEdits().entryToggles(), entries);
            modPriorities = draft.almostUnifiedEdits().modPriorities();
            ignoredTags = draft.almostUnifiedEdits().ignoredTags();
        }
        format = "kubejs".equals(next.packFormat()) ? "kubejs" : "datapack";
    }

    /** Keeps the staged plan while the companion settings move from staged to saved. */
    void companionsSaved(OpenUiPayload next) {
        payload = next;
        clearCompanions();
    }

    private void clearCompanions() {
        woodTypes.clear();
        entries.clear();
        modPriorities = null;
        ignoredTags = null;
    }

    private void loadPlan(PatchPlan plan) {
        tags.clear();
        rewrites.clear();
        removals.clear();
        conversions.clear();
        if (plan == null) {
            return;
        }
        plan.tagAdditions().forEach(addition -> setTag(addition.tag(), addition.items(), true));
        plan.recipeRewrites().forEach(rewrite ->
                rewrites.put(new RewriteKey(rewrite.recipeId(), rewrite.fromItem()), rewrite));
        removals.addAll(plan.recipeRemovals());
        conversions.addAll(plan.customConversions());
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
        } else if (tags.containsKey(id)) {
            tags.get(id).removeAll(Set.copyOf(items));
            if (tags.get(id).isEmpty()) tags.remove(id);
        }
    }

    static List<String> itemIds(DuplicateGroup group) {
        return group.items().stream().map(DuplicateGroup.Item::id).toList();
    }

    boolean hasRewrite(HardcodedRecipeFinding finding) {
        return rewrites.containsKey(new RewriteKey(finding.recipeId(), finding.hardcodedItem()));
    }

    void setRewrite(HardcodedRecipeFinding finding, boolean staged) {
        var key = new RewriteKey(finding.recipeId(), finding.hardcodedItem());
        if (staged) {
            rewrites.putIfAbsent(key, new PatchPlan.RecipeRewrite(finding.recipeId(), finding.hardcodedItem(),
                    plainTag(finding.suggestedTag()), null));
        } else {
            rewrites.remove(key);
        }
    }

    /** Returns the tag that replaces this item in the recipe, or null. */
    String replacement(String recipe, String item) {
        var rewrite = rewrites.get(new RewriteKey(recipe, item));
        return rewrite == null ? null : rewrite.toTag();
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

    boolean woodStaged(String mod, String wood) {
        return woodTypes.getOrDefault(mod, Map.of()).containsKey(wood);
    }

    boolean entryStaged(String mod, String entry) {
        return entries.getOrDefault(mod, Map.of()).containsKey(entry);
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
        var groups = new LinkedHashMap<String, DuplicateGroup>();
        report.duplicateGroups().forEach(group -> groups.put(group.id(), group));
        for (HardcodedRecipeFinding finding : report.hardcodedRecipes()) {
            // These rewrites use a tag that only works once the duplicate items are in it.
            DuplicateGroup group = finding.duplicateGroupId() == null ? null : groups.get(finding.duplicateGroupId());
            String tag = replacement(finding.recipeId(), finding.hardcodedItem());
            if (group != null && tag != null && !isRemoved(finding.recipeId())) {
                additions.computeIfAbsent(plainTag(tag), key -> new LinkedHashSet<>()).addAll(itemIds(group));
            }
        }
        return new PatchPlan(report.mcVersion(), report.loader(), PersistentPackApplier.PACK_NAME,
                additions.entrySet().stream()
                        .map(entry -> new PatchPlan.TagAddition(entry.getKey(), List.copyOf(entry.getValue()))).toList(),
                rewrites.values().stream().filter(rewrite -> !isRemoved(rewrite.recipeId())).toList(),
                conversions, List.copyOf(removals));
    }

    ActionRequest request(ActionType type, String projectName) {
        return new ActionRequest(type, plan(), new EveryCompatEdits(woodTypes, entries),
                new AlmostUnifiedEdits(modPriorities, ignoredTags), format, projectName);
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

    /** True when any staged Every Compat toggle turns something off, which deletes those blocks from worlds. */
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

    List<Entry> entries() {
        var result = new ArrayList<Entry>();
        tags.forEach((tag, items) -> items.forEach(item -> result.add(new Entry(item, "Tag #" + tag + " + " + item,
                () -> setTag(tag, List.of(item), false)))));
        rewrites.forEach((key, rewrite) -> result.add(new Entry(key.item(), "Rewrite " + key.recipe() + ": "
                + key.item() + " -> #" + plainTag(rewrite.toTag()), () -> rewrites.remove(key))));
        removals.forEach(recipe -> result.add(new Entry(null, "Disable " + recipe, () -> removals.remove(recipe))));
        conversions.forEach(conversion -> result.add(new Entry(conversion.outputItem(), "Convert "
                + conversion.inputItem() + " -> " + conversion.outputItem(), () -> conversions.remove(conversion))));
        woodTypes.forEach((mod, values) -> values.forEach((name, enabled) -> result.add(new Entry(null,
                (enabled ? "Enable" : "Disable") + " wood " + mod + ":" + name + (enabled ? "" : " (removes placed blocks)"), () -> unstage(woodTypes, mod, name)))));
        entries.forEach((mod, values) -> values.forEach((name, enabled) -> result.add(new Entry(null,
                (enabled ? "Enable" : "Disable") + " blocks " + mod + ":" + name + (enabled ? "" : " (removes placed blocks)"), () -> unstage(entries, mod, name)))));
        if (modPriorities != null) {
            result.add(new Entry(null, "Mod priority: " + String.join(", ", modPriorities), () -> modPriorities = null));
        }
        if (ignoredTags != null) {
            result.add(new Entry(null, "Ignored tags: " + String.join(", ", ignoredTags), () -> ignoredTags = null));
        }
        return result;
    }
}
