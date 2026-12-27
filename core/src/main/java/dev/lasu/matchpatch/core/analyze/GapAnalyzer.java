package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.export.PatchPlan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.stream.Collectors;

import dev.lasu.matchpatch.core.model.RecipeFluids;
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
        var safe = withoutPlanClashes(snapshot, index, hardcoded, duplicates, collisions, untagged, brokenTags);
        hardcoded = safe.rewrites();
        untagged = safe.items();
        brokenTags = safe.brokenTags();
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

    private record Suggestions(List<HardcodedRecipeFinding> rewrites, List<UntaggedFinding> items,
                               List<BrokenTagFinding> brokenTags) {}

    /**
     * The cheap per-ingredient guard in {@link HardcodedVanillaDetector} misses partial overlaps: Mekanism makes a raw
     * lead block from 8 #raw_materials/lead + 1 Mekanism raw lead, so rewriting TFMG's 9 TFMG raw lead to 9
     * #raw_materials/lead makes 9 Mekanism raw lead craft two different blocks. Run the full collision check on the
     * rewrites Fix all would stage and drop the ones it blames, until none are left.
     */
    private static Suggestions withoutPlanClashes(RegistrySnapshot snapshot, TagIndex index,
                                                  List<HardcodedRecipeFinding> findings,
                                                  List<DuplicateGroup> groups,
                                                  List<RecipeCollisionFinding> baseline,
                                                  List<UntaggedFinding> untagged,
                                                  List<BrokenTagFinding> brokenTags) {
        var groupItems = new HashMap<String, List<String>>();
        groups.forEach(group -> groupItems.put(group.id(), group.items().stream().map(DuplicateGroup.Item::id).toList()));
        var kept = findings;
        var bridges = brokenTags;
        for (int pass = 0; pass < 4 && (!kept.isEmpty() || !untagged.isEmpty() || hasBridges(bridges)); pass++) {
            // Select shown can combine the Items and Recipes tabs. A rewrite safe in isolation
            // may consume a new item from a tag addition or a bridge and shadow another recipe.
            var rewrites = new ArrayList<PatchPlan.RecipeRewrite>();
            var additions = new LinkedHashMap<String, Set<String>>();
            for (var item : untagged) {
                additions.computeIfAbsent(item.suggestedTag(), key -> new LinkedHashSet<>()).add(item.itemId());
            }
            for (var bridge : bridges) {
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
                return new Suggestions(kept, untagged, bridges); // The exporter rejects this plan anyway; nothing to compare.
            }
            if (clashes.isEmpty()) return new Suggestions(kept, untagged, bridges);
            var rewritten = kept.stream().map(HardcodedRecipeFinding::recipeId).collect(Collectors.toSet());
            var blamedRecipes = new HashSet<String>();
            var blamedInputs = new HashSet<String>();
            for (var clash : clashes) {
                boolean direct = false;
                if (rewritten.contains(clash.recipeA())) { blamedRecipes.add(clash.recipeA()); direct = true; }
                if (rewritten.contains(clash.recipeB())) { blamedRecipes.add(clash.recipeB()); direct = true; }
                // Without a direct edit, an item addition or a duplicate group can cause the overlap.
                if (!direct) blamedInputs.addAll(clashInputs(clash));
            }
            var next = kept.stream().filter(finding -> !blamedRecipes.contains(finding.recipeId()))
                    .filter(finding -> {
                        var items = finding.duplicateGroupId() == null ? null : groupItems.get(finding.duplicateGroupId());
                        return items == null || items.stream().noneMatch(blamedInputs::contains);
                    }).toList();
            if (next.size() == kept.size()) {
                // Check each clash's concrete witness against tags consumed by its two recipes.
                // Keep unrelated suggestions for the same item, e.g. its dietary tags, and safe bridges.
                var recipeTags = recipeTagIngredients(snapshot, clashes);
                var remainingItems = untagged.stream()
                        .filter(f -> clashes.stream().noneMatch(clash ->
                                clashInputs(clash).contains(f.itemId())
                                        && clashUsesTag(clash, recipeTags, index, normalizeTag(f.suggestedTag()))))
                        .toList();
                var nextBridges = new ArrayList<BrokenTagFinding>(bridges.size());
                boolean disabledBridge = false;
                for (var bridge : bridges) {
                    if (bridge.suggestedBridgeTag() == null) {
                        nextBridges.add(bridge);
                        continue;
                    }
                    String bridgeTag = normalizeTag(bridge.tag());
                    String targetTag = normalizeTag(bridge.suggestedBridgeTag());
                    Set<String> targetMembers = planTagMembers(targetTag, index, additions);
                    var matchingClashes = clashes.stream()
                            .filter(clash -> clashUsesTag(clash, recipeTags, index, bridgeTag)
                                    && clashInputs(clash).stream().anyMatch(targetMembers::contains))
                            .toList();
                    if (matchingClashes.isEmpty()) {
                        nextBridges.add(bridge);
                    } else {
                        disabledBridge = true;
                        nextBridges.add(disableBridge(bridge, matchingClashes));
                    }
                }
                if (remainingItems.size() == untagged.size() && !disabledBridge) break;
                untagged = remainingItems;
                bridges = List.copyOf(nextBridges);
            }
            kept = next;
        }
        return new Suggestions(kept, untagged, bridges);
    }

    private static boolean hasBridges(List<BrokenTagFinding> bridges) {
        return bridges.stream().anyMatch(bridge -> bridge.suggestedBridgeTag() != null);
    }

    private static String normalizeTag(String raw) {
        String tag = raw.startsWith("#") ? raw.substring(1) : raw;
        return tag.contains(":") ? tag : "minecraft:" + tag;
    }

    private static Set<String> clashInputs(RecipeCollisionFinding clash) {
        if (clash.conflictingInput() == null) return Set.of();
        var inputs = new HashSet<String>();
        if (RecipeFluids.create(clash.recipeType())) {
            // Only a bare item ID can be the effect of an item tag addition. Measured entries are fluids.
            for (String part : clash.conflictingInput().split(" \\+ ")) {
                if (!part.contains(" ")) inputs.add(part);
            }
            return inputs;
        }
        for (String token : clash.conflictingInput().split("[\\s,;]+")) {
            if (token.indexOf(':') > 0) inputs.add(token.startsWith("#") ? token.substring(1) : token);
        }
        return inputs;
    }

    private static Map<String, Set<String>> recipeTagIngredients(RegistrySnapshot snapshot,
                                                                 List<RecipeCollisionFinding> clashes) {
        var involved = new HashSet<String>();
        for (var clash : clashes) {
            involved.add(clash.recipeA());
            involved.add(clash.recipeB());
        }
        var tagsByRecipe = new HashMap<String, Set<String>>();
        for (var recipe : snapshot.recipes()) {
            if (!involved.contains(recipe.id())) continue;
            var tags = new HashSet<String>();
            for (var ingredient : recipe.ingredients()) {
                if ("tag".equals(ingredient.kind()) && ingredient.value() != null && !ingredient.value().isBlank()) {
                    tags.add(normalizeTag(ingredient.value()));
                }
            }
            tagsByRecipe.put(recipe.id(), tags);
        }
        return tagsByRecipe;
    }

    private static boolean clashUsesTag(RecipeCollisionFinding clash, Map<String, Set<String>> recipeTags,
                                        TagIndex index, String tag) {
        for (String recipeId : List.of(clash.recipeA(), clash.recipeB())) {
            for (String used : recipeTags.getOrDefault(recipeId, Set.of())) {
                if (used.equals(tag) || index.dependsOn(used, tag)) return true;
            }
        }
        return false;
    }

    private static Set<String> planTagMembers(String targetTag, TagIndex index, Map<String, Set<String>> additions) {
        var members = new HashSet<String>();
        var pending = new ArrayDeque<String>();
        var visited = new HashSet<String>();
        pending.add(targetTag);
        while (!pending.isEmpty()) {
            String tag = pending.removeFirst();
            if (!visited.add(tag)) continue;
            members.addAll(index.members(tag));
            for (var entry : additions.entrySet()) {
                String addedTag = normalizeTag(entry.getKey());
                if (!addedTag.equals(tag) && !index.dependsOn(tag, addedTag)) continue;
                for (String value : entry.getValue()) {
                    if (value.startsWith("#")) {
                        pending.addLast(normalizeTag(value));
                    } else {
                        members.add(value);
                    }
                }
            }
        }
        return members;
    }

    private static BrokenTagFinding disableBridge(BrokenTagFinding bridge, List<RecipeCollisionFinding> clashes) {
        var sample = clashes.get(0);
        String reason = "The recipe tag uses a different namespace. Bridging " + bridge.suggestedBridgeTag()
                + " is disabled because it would cause "
                + (clashes.size() == 1 ? "a recipe collision" : clashes.size() + " recipe collisions")
                + " (" + sample.recipeA() + " vs " + sample.recipeB() + ").";
        return new BrokenTagFinding(bridge.id(), bridge.tag(), bridge.issueKind(), bridge.recipeCount(),
                bridge.sampleRecipes(), null, 0, reason);
    }

    private static double proportion(long affected, long total) {
        return total == 0 ? 0 : Math.min(1, (double) affected / total);
    }
}
