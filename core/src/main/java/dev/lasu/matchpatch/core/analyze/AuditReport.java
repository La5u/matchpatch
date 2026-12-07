package dev.lasu.matchpatch.core.analyze;

import java.util.List;

public record AuditReport(
        String mcVersion,
        String loader,
        String tagNamespace,
        Summary summary,
        List<UntaggedFinding> untaggedLookalikes,
        List<HardcodedRecipeFinding> hardcodedRecipes,
        List<DuplicateGroup> duplicateGroups,
        WoodMatrix woodMatrix,
        List<RecipeCollisionFinding> recipeCollisions,
        List<BrokenTagFinding> brokenTags,
        List<String> warnings
) {}
