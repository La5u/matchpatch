package dev.lasu.matchpatch.core.analyze;

public record HardcodedRecipeFinding(
        String id,
        String recipeId,
        String modId,
        String recipeType,
        String resultItem,
        int resultCount,
        String hardcodedItem,
        String suggestedTag,
        String category,
        double confidence,
        String reason,
        boolean rewritable,
        String duplicateGroupId
) {}
