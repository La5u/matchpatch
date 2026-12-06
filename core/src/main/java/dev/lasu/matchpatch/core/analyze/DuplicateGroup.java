package dev.lasu.matchpatch.core.analyze;

import java.util.List;

public record DuplicateGroup(
        String id,
        String normalizedName,
        String suggestedTag,
        List<Item> items,
        List<String> sharedTags
) {
    public record Item(String id, String modId, String displayName) {}
}
