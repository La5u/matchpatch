package dev.lasu.compatlens.core.analyze;

import dev.lasu.compatlens.core.model.ItemInfo;
import dev.lasu.compatlens.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class UntaggedLookalikeDetector {
    public static List<UntaggedFinding> detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static List<UntaggedFinding> detect(RegistrySnapshot snapshot, TagIndex index) {
        var findings = new ArrayList<UntaggedFinding>();
        for (ItemInfo item : snapshot.items()) {
            if (!ItemNames.modded(item)) {
                continue;
            }
            var tags = index.tags(item.id());
            var match = IngredientClassifier.classify(item, tags, index.itemIds());
            if (match == null || switch (match.category()) {
                case WHEAT, EGG, SUGAR -> true;
                default -> false;
            }) {
                continue;
            }
            String tag = match.category().tag(snapshot.tagNamespace());
            if (!tags.contains(tag)) {
                findings.add(new UntaggedFinding("untagged:" + item.id() + "->" + tag,
                        item.id(), item.modId(), item.displayName(), match.category().id(), tag,
                        match.confidence(), match.reason() + "; missing #" + tag, List.copyOf(tags),
                        item.isFood(), item.nutrition()));
            }
        }
        findings.sort(Comparator.comparing(UntaggedFinding::id));
        return List.copyOf(findings);
    }
}
