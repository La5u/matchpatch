package dev.lasu.compatlens.core.model;

import java.util.List;

public record RecipeInfo(
        String id, String modId, String type, String resultItem,
        int resultCount, List<IngredientRef> ingredients, String rawJson) {

    public RecipeInfo {
        ingredients = List.copyOf(ingredients);
    }
}
