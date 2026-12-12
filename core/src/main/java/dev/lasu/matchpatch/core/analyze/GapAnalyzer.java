package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.export.PatchPlan;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.stream.Collectors;

import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.Map;

public final class GapAnalyzer {
    public static AuditReport analyze(RegistrySnapshot snapshot) {
        return analyze(snapshot, Set.of());
    }

    public static AuditReport analyze(RegistrySnapshot snapshot, Set<String> ignored) {
        TagIndex index = new TagIndex(snapshot);
        var untagged = UntaggedLookalikeDetector.detect(snapshot, index);
        var groups = DuplicateNameDetector.detect(snapshot, index, true);
        var hardcoded = HardcodedVanillaDetector.detect(snapshot, index, groups);
        var duplicates = groups.stream().filter(group -> !group.sharedTags().contains(group.suggestedTag())).toList();
        var collisions = RecipeCollisionDetector.detect(snapshot, index);
        var brokenTags = BrokenTagDetector.detect(snapshot, index);
        var safe = withoutPlanClashes(snapshot, hardcoded, duplicates, collisions, untagged, brokenTags);
        hardcoded = safe.rewrites();
        untagged = safe.items();
        // Suppression is presentation-only. Never hide conflicts from the safety checks above.
        if (!ignored.isEmpty()) {
            untagged = untagged.stream().filter(f -> !ignored.contains(f.id())).toList();
            duplicates = duplicates.stream().filter(f -> !ignored.contains(f.id())).toList();
            hardcoded = hardcoded.stream().filter(f -> !ignored.contains(f.id())
                    && (f.duplicateGroupId() == null || !ignored.contains(f.duplicateGroupId()))).toList();
            collisions = collisions.stream().filter(f -> !ignored.contains(f.id())).toList();
            brokenTags = brokenTags.stream().filter(f -> !ignored.contains(f.id())).toList();
        }
        var wood = WoodMatrixDetector.detect(snapshot, index);

        int woodGaps = 0;
        long woodCells = 0;
        for (Map<String, Integer> row : wood.coverage().values()) {
            woodGaps += (int) row.values().stream().filter(count -> count == 0).count();
            woodCells += row.size();
        }

        long moddedItems = snapshot.items().stream().filter(ItemNames::modded).count();
        long moddedRecipes = snapshot.recipes().stream()
                .filter(recipe -> !"minecraft".equals(recipe.modId()) && !recipe.id().startsWith("minecraft:"))
                .count();
        long affectedRecipes = hardcoded.stream().map(HardcodedRecipeFinding::recipeId).distinct().count();
        long duplicateItems = duplicates.stream().mapToLong(group -> group.items().size()).sum();
        // Each detector contributes up to a quarter of the score.
        double share = proportion(untagged.size(), moddedItems) + proportion(affectedRecipes, moddedRecipes)
                + proportion(duplicateItems, moddedItems) + proportion(woodGaps, woodCells);
        int score = 100 - (int) Math.ceil(25 * share);
        Summary summary = new Summary(snapshot.mods().size(), snapshot.items().size(), snapshot.recipes().size(),
                untagged.size(), hardcoded.size(), duplicates.size(), woodGaps, score, collisions.size(), brokenTags.size());
        return new AuditReport(snapshot.mcVersion(), snapshot.loader(), snapshot.tagNamespace(),
                summary, untagged, hardcoded, duplicates, wood, collisions, brokenTags, snapshot.warnings());
    }

    private record Suggestions(List<HardcodedRecipeFinding> rewrites, List<UntaggedFinding> items) {}

    /**
     * The cheap per-ingredient guard in {@link HardcodedVanillaDetector} misses partial overlaps: Mekanism makes a raw
     * lead block from 8 #raw_materials/lead + 1 Mekanism raw lead, so rewriting TFMG's 9 TFMG raw lead to 9
     * #raw_materials/lead makes 9 Mekanism raw lead craft two different blocks. Run the full collision check on the
     * rewrites Fix all would stage and drop the ones it blames, until none are left.
     */
    private static Suggestions withoutPlanClashes(RegistrySnapshot snapshot, List<HardcodedRecipeFinding> findings,
                                                            List<DuplicateGroup> groups,
                                                            List<RecipeCollisionFinding> baseline,
                                                            List<UntaggedFinding> untagged,
                                                            List<BrokenTagFinding> brokenTags) {
        var groupItems = new HashMap<String, List<String>>();
        groups.forEach(group -> groupItems.put(group.id(), group.items().stream().map(DuplicateGroup.Item::id).toList()));
        var kept = findings;
        for (int pass = 0; pass < 4 && (!kept.isEmpty() || !untagged.isEmpty()); pass++) {
            // Select shown can combine the Items and Recipes tabs. A rewrite safe in isolation
            // may consume a new item from a tag addition or a bridge and shadow another recipe.
            var rewrites = new ArrayList<PatchPlan.RecipeRewrite>();
            var additions = new LinkedHashMap<String, Set<String>>();
            for (var item : untagged) {
                additions.computeIfAbsent(item.suggestedTag(), key -> new LinkedHashSet<>()).add(item.itemId());
            }
            for (var bridge : brokenTags) {
                if (bridge.suggestedBridgeTag() != null) {
                    additions.computeIfAbsent(bridge.tag(), key -> new LinkedHashSet<>()).add(bridge.suggestedBridgeTag());
                }
            }
            for (var finding : kept) {
                if (!finding.rewritable()) continue;
                String tag = finding.suggestedTag().startsWith("#") ? finding.suggestedTag().substring(1) : finding.suggestedTag();
                rewrites.add(new PatchPlan.RecipeRewrite(finding.recipeId(), finding.hardcodedItem(), tag, null));
                var items = finding.duplicateGroupId() == null ? null : groupItems.get(finding.duplicateGroupId());
                if (items != null) additions.computeIfAbsent(tag, key -> new LinkedHashSet<>()).addAll(items);
            }
            var plan = new PatchPlan(snapshot.mcVersion(), snapshot.loader(), "check",
                    additions.entrySet().stream().map(e -> new PatchPlan.TagAddition(e.getKey(), List.copyOf(e.getValue()))).toList(),
                    rewrites, List.of());
            List<RecipeCollisionFinding> clashes;
            try {
                clashes = PlanCollisionChecker.check(snapshot, plan, baseline);
            } catch (RuntimeException e) {
                return new Suggestions(kept, untagged); // The exporter rejects this plan anyway; nothing to compare.
            }
            if (clashes.isEmpty()) return new Suggestions(kept, untagged);
            var rewritten = kept.stream().map(HardcodedRecipeFinding::recipeId).collect(Collectors.toSet());
            var blamedRecipes = new HashSet<String>();
            var blamedInputs = new HashSet<String>();
            for (var clash : clashes) {
                boolean direct = false;
                if (rewritten.contains(clash.recipeA())) { blamedRecipes.add(clash.recipeA()); direct = true; }
                if (rewritten.contains(clash.recipeB())) { blamedRecipes.add(clash.recipeB()); direct = true; }
                // Without a direct edit, an item addition or a duplicate group can cause the overlap.
                if (!direct && clash.conflictingInput() != null) {
                    for (String token : clash.conflictingInput().split("[\\s,;]+")) {
                        if (token.indexOf(':') > 0) blamedInputs.add(token.startsWith("#") ? token.substring(1) : token);
                    }
                }
            }
            var next = kept.stream().filter(finding -> !blamedRecipes.contains(finding.recipeId()))
                    .filter(finding -> {
                        var items = finding.duplicateGroupId() == null ? null : groupItems.get(finding.duplicateGroupId());
                        return items == null || items.stream().noneMatch(blamedInputs::contains);
                    }).toList();
            if (next.size() == kept.size()) {
                // Check the concrete witness against tags consumed by either clashing recipe.
                // Keep unrelated suggestions for the same item, e.g. its dietary tags.
                var involved = new HashSet<String>();
                for (var clash : clashes) {
                    involved.add(clash.recipeA());
                    involved.add(clash.recipeB());
                }
                var usedTags = snapshot.recipes().stream().filter(r -> involved.contains(r.id()))
                        .flatMap(r -> r.ingredients().stream()).filter(i -> "tag".equals(i.kind()))
                        .map(i -> i.value().startsWith("#") ? i.value().substring(1) : i.value())
                        .collect(Collectors.toSet());
                var remaining = untagged.stream().filter(f -> !blamedInputs.contains(f.itemId())
                        || !usedTags.contains(f.suggestedTag())).toList();
                if (remaining.size() == untagged.size()) break;
                untagged = remaining;
            }
            kept = next;
        }
        return new Suggestions(kept, untagged);
    }

    private static double proportion(long affected, long total) {
        return total == 0 ? 0 : Math.min(1, (double) affected / total);
    }
}
