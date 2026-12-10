package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

public final class UntaggedLookalikeDetector {
    private static final Set<String> ORIGINS_MOD_IDS = Set.of("origins", "origins_forge", "apoli");

    public static List<UntaggedFinding> detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static List<UntaggedFinding> detect(RegistrySnapshot snapshot, TagIndex index) {
        var findings = new ArrayList<UntaggedFinding>();
        boolean hasOrigins = snapshot.mods().stream()
                .anyMatch(mod -> mod.modId() != null && ORIGINS_MOD_IDS.contains(mod.modId()))
                || (snapshot.mods().isEmpty() && snapshot.tags().keySet().stream()
                        .anyMatch(tag -> tag.startsWith("origins:") || tag.startsWith("#origins:")));
        boolean hasThirstMod = UtilityTagDetector.hasThirstMod(snapshot);
        String namespace = snapshot.tagNamespace();
        String originsMeatTag = IngredientCategory.ORIGINS_MEAT.tag(namespace);
        for (ItemInfo item : snapshot.items()) {
            if (!ItemNames.modded(item)) {
                continue;
            }
            var tags = index.tags(item.id());
            UtilityTagDetector.addFindings(findings, item, tags, namespace, hasThirstMod);
            if (hasOrigins && !tags.contains(originsMeatTag) && !tags.contains("origins:ignore_diet")) {
                var dietMatch = IngredientClassifier.classifyOriginsMeat(item, tags);
                if (dietMatch != null) {
                    addFinding(findings, item, tags, dietMatch, originsMeatTag,
                            " for Origins carnivore and vegetarian diet compatibility");
                }
            }
            var form = ConventionalMaterialForm.detect(item, index);
            if (form != null) {
                String materialTag = form.tag(namespace);
                // A populated conventional tag corroborates singleton suggestions.
                if (!tags.contains(materialTag) && !index.members(materialTag).isEmpty()) {
                    findings.add(new UntaggedFinding("untagged:" + item.id() + "->" + materialTag,
                            item.id(), item.modId(), item.displayName(), form.family(), materialTag, 0.94,
                            "Item ID and form match the existing #" + materialTag + " tag.", List.copyOf(tags),
                            item.isFood(), item.nutrition()));
                    continue;
                }
            }
            var match = IngredientClassifier.classify(item, tags, index);
            if (match == null || switch (match.category()) {
                case WHEAT, EGG, SUGAR -> true;
                default -> false;
            }) {
                continue;
            }
            String tag = match.category() == IngredientCategory.MILK ? IngredientClassifier.milkTag(namespace, index)
                    : MaterialForms.tag(match.category(), namespace, item.id());
            if (!tags.contains(tag)) {
                addFinding(findings, item, tags, match, tag, "");
            }
        }
        findings.sort(Comparator.comparing(UntaggedFinding::id));
        return withoutNewCollisions(snapshot, index, findings);
    }

    /** Skips items whose mod gave them their own versions of recipes that use the tag (Aether skyroot planks). */
    private static List<UntaggedFinding> withoutNewCollisions(RegistrySnapshot snapshot, TagIndex index,
                                                             List<UntaggedFinding> findings) {
        var merges = new java.util.HashMap<String, String>();
        findings.forEach(finding -> merges.putIfAbsent(finding.itemId(), finding.suggestedTag()));
        Set<String> clashes = TagMergeCollisions.newClashes(snapshot, index, merges);
        if (clashes.isEmpty()) return List.copyOf(findings);
        var excluded = new java.util.HashSet<String>();
        for (var recipe : snapshot.recipes()) {
            if (!clashes.contains(recipe.id())) continue;
            recipe.ingredients().forEach(ingredient -> {
                if ("item".equals(ingredient.kind()) && merges.containsKey(ingredient.value())) {
                    excluded.add(ingredient.value());
                }
            });
        }
        return findings.stream().filter(finding -> !excluded.contains(finding.itemId())).toList();
    }

    private static void addFinding(List<UntaggedFinding> findings, ItemInfo item, Set<String> tags,
                                   IngredientClassifier.Match match, String tag, String reasonSuffix) {
        findings.add(new UntaggedFinding("untagged:" + item.id() + "->" + tag,
                item.id(), item.modId(), item.displayName(), match.category().id(), tag,
                match.confidence(), match.reason() + "; missing #" + tag + reasonSuffix, List.copyOf(tags),
                item.isFood(), item.nutrition()));
    }
}
