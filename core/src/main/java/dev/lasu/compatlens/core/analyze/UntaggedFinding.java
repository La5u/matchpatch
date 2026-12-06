package dev.lasu.compatlens.core.analyze;

import java.util.List;

public record UntaggedFinding(
        String id,
        String itemId,
        String modId,
        String displayName,
        String category,
        String suggestedTag,
        double confidence,
        String reason,
        List<String> existingTags,
        boolean isFood,
        int nutrition
) {}
