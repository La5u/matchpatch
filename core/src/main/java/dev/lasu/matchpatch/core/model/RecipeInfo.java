package dev.lasu.matchpatch.core.model;

import java.util.List;

public record RecipeInfo(
        String id, String modId, String type, String resultItem,
        int resultCount, List<IngredientRef> ingredients, String rawJson, boolean rewritable) {

    public RecipeInfo {
        ingredients = List.copyOf(ingredients);
        rewritable = rawJson != null && !rawJson.isBlank();
    }

    public RecipeInfo(String id, String modId, String type, String resultItem,
                      int resultCount, List<IngredientRef> ingredients, String rawJson) {
        this(id, modId, type, resultItem, resultCount, ingredients, rawJson, rawJson != null);
    }
}
