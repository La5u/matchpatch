package dev.lasu.matchpatch.core.analyze;

/** Crafting and cooking results are item IDs. Processing results can include measured fluids and byproducts. */
public record RecipeCollisionFinding(
        String id, String recipeA, String recipeB, String modA, String modB,
        String recipeType, String resultA, String resultB, String conflictingInput, String reason
) {}
