package dev.lasu.matchpatch.core.export;

import java.util.List;

public record PatchPlan(
        String mcVersion,
        String loader,
        String packName,
        List<TagAddition> tagAdditions,
        List<RecipeRewrite> recipeRewrites,
        List<CustomConversion> customConversions,
        List<String> recipeRemovals
) {
    public PatchPlan {
        tagAdditions = copy(tagAdditions);
        recipeRewrites = copy(recipeRewrites);
        customConversions = copy(customConversions);
        recipeRemovals = copy(recipeRemovals);
    }

    public PatchPlan(String mcVersion, String loader, String packName, List<TagAddition> tagAdditions,
                     List<RecipeRewrite> recipeRewrites, List<CustomConversion> customConversions) {
        this(mcVersion, loader, packName, tagAdditions, recipeRewrites, customConversions, List.of());
    }

    private static <T> List<T> copy(List<T> values) {
        return values == null ? List.of() : List.copyOf(values);
    }

    public record TagAddition(String tag, List<String> items) {
        public TagAddition {
            items = copy(items);
        }
    }

    public record RecipeRewrite(String recipeId, String fromItem, String toTag, Integer outputCountOverride) {}

    public record CustomConversion(String id, String inputItem, String outputItem, int outputCount) {}
}
