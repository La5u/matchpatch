package dev.lasu.matchpatch.core.analyze;

public record RecipeCollisionFinding(
        String id, String recipeA, String recipeB, String modA, String modB,
        String recipeType, String resultA, String resultB, String conflictingInput, String reason
) {}
