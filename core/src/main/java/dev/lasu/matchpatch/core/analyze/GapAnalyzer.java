package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.Map;

public final class GapAnalyzer {
    public static AuditReport analyze(RegistrySnapshot snapshot) {
        TagIndex index = new TagIndex(snapshot);
        var untagged = UntaggedLookalikeDetector.detect(snapshot, index);
        var groups = DuplicateNameDetector.detect(snapshot, index, true);
        var hardcoded = HardcodedVanillaDetector.detect(snapshot, index, groups);
        var duplicates = groups.stream().filter(group -> !group.sharedTags().contains(group.suggestedTag())).toList();
        var collisions = RecipeCollisionDetector.detect(snapshot, index);
        var brokenTags = BrokenTagDetector.detect(snapshot, index);
        var wood = WoodMatrixDetector.detect(snapshot, index);

        int woodGaps = 0;
        long woodCells = 0;
        for (Map<String, Integer> row : wood.coverage().values()) {
            woodGaps += (int) row.values().stream().filter(count -> count == 0).count();
            woodCells += row.size();
        }

        long moddedItems = snapshot.items().stream().filter(ItemNames::modded).count();
        long moddedRecipes = snapshot.recipes().stream()
                .filter(recipe -> !"minecraft".equals(recipe.modId()) && !recipe.id().startsWith("minecraft:"))
                .count();
        long affectedRecipes = hardcoded.stream().map(HardcodedRecipeFinding::recipeId).distinct().count();
        long duplicateItems = duplicates.stream().mapToLong(group -> group.items().size()).sum();
        // Each detector contributes up to a quarter of the score.
        double share = proportion(untagged.size(), moddedItems) + proportion(affectedRecipes, moddedRecipes)
                + proportion(duplicateItems, moddedItems) + proportion(woodGaps, woodCells);
        int score = 100 - (int) Math.ceil(25 * share);
        Summary summary = new Summary(snapshot.mods().size(), snapshot.items().size(), snapshot.recipes().size(),
                untagged.size(), hardcoded.size(), duplicates.size(), woodGaps, score, collisions.size(), brokenTags.size());
        return new AuditReport(snapshot.mcVersion(), snapshot.loader(), snapshot.tagNamespace(),
                summary, untagged, hardcoded, duplicates, wood, collisions, brokenTags, snapshot.warnings());
    }

    private static double proportion(long affected, long total) {
        return total == 0 ? 0 : Math.min(1, (double) affected / total);
    }
}
