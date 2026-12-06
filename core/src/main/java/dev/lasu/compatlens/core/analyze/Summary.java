package dev.lasu.compatlens.core.analyze;

public record Summary(
        int modsScanned,
        int itemsScanned,
        int recipesScanned,
        int untaggedCount,
        int hardcodedRecipeCount,
        int duplicateGroupCount,
        int woodGapCount,
        int healthScore
) {}
