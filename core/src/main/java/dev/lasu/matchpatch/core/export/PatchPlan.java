package dev.lasu.matchpatch.core.export;

import dev.lasu.matchpatch.core.model.RecipeFluids;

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
                                Integer slotIndex, FluidEdit fluid) {
        public RecipeRewrite {
            if (fluid != null && (fromItem != null || toTag != null || outputCountOverride != null || slotIndex != null)) {
                throw new IllegalArgumentException("Fluid edits need their own recipe change");
            }
        }

        public RecipeRewrite(String recipeId, FluidEdit fluid) {
            this(recipeId, null, null, null, null, fluid);
        }

        public RecipeRewrite(String recipeId, String fromItem, String toTag, Integer outputCountOverride, Integer slotIndex) {
            this(recipeId, fromItem, toTag, outputCountOverride, slotIndex, null);
        }

        public RecipeRewrite(String recipeId, String fromItem, String toTag, Integer outputCountOverride) {
            this(recipeId, fromItem, toTag, outputCountOverride, null);
        }

        /** Whether this rewrite has an item selector. Fluid edits are separate, including in old draft files. */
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

    /** Amounts stay in the machine's native units. The original amount and selector protect against stale drafts. */
    public record FluidEdit(int slot, boolean output, String from, long originalAmount, String to, long amount) {
        public FluidEdit(RecipeFluids.Stack original, String to, long amount) {
            this(original.slot(), original.output(), original.selector(), original.amount(), to, amount);
        }

        public FluidEdit {
            if (slot < 0 || slot >= 9 || from == null || to == null || from.isBlank() || to.isBlank()
                    || amount < 1 || amount > Integer.MAX_VALUE || originalAmount < 1 || originalAmount > Integer.MAX_VALUE
                    || output && to.startsWith("#")) {
                throw new IllegalArgumentException("Invalid fluid slot, selector or amount");
            }
        }

        public String label() {
            return (output ? "Fluid output " : "Fluid input ") + (slot + 1);
        }
    }

    public record CustomConversion(String id, String inputItem, String outputItem, int outputCount) {}
}
