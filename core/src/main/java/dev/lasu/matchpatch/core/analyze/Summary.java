package dev.lasu.matchpatch.core.analyze;

public record Summary(
        int modsScanned,
        int itemsScanned,
        int recipesScanned,
        int untaggedCount,
        int hardcodedRecipeCount,
        int duplicateGroupCount,
        int woodGapCount,
        int healthScore,
        int collisionCount,
        int brokenTagCount
) {}
