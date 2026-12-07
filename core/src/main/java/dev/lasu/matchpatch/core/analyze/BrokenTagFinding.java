package dev.lasu.matchpatch.core.analyze;

import java.util.List;

public record BrokenTagFinding(
        String id, String tag, String issueKind, int recipeCount, List<String> sampleRecipes,
        String suggestedBridgeTag, int bridgeMemberCount, String reason
) {}
