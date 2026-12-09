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

    /**
     * A selector-based rewrite, an output count override, or an exact edit of a preview slot.
     * Bare replacement IDs and IDs prefixed with # are tags. Use item:namespace:path for items.
     * A null slot index keeps the original recipe-wide selector behavior.
     */
    public record RecipeRewrite(String recipeId, String fromItem, String toTag, Integer outputCountOverride,
                                Integer slotIndex) {
        public RecipeRewrite(String recipeId, String fromItem, String toTag, Integer outputCountOverride) {
            this(recipeId, fromItem, toTag, outputCountOverride, null);
        }

        public boolean hasInput() {
            return slotIndex != null || (fromItem != null && !fromItem.isBlank());
        }

        public String replacement() {
            if (toTag == null || toTag.isBlank()) {
                throw new IllegalArgumentException("Missing replacement ingredient");
            }
            if (toTag.startsWith("item:") && toTag.indexOf(':', "item:".length()) >= 0) {
                return toTag.substring("item:".length());
            }
            return toTag.startsWith("#") ? toTag : "#" + toTag;
        }
    }

    public record CustomConversion(String id, String inputItem, String outputItem, int outputCount) {}
}
