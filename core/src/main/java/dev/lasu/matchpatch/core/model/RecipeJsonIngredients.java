package dev.lasu.matchpatch.core.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public final class RecipeJsonIngredients {
    private static final Set<String> INPUTS = Set.of("ingredients", "ingredient", "inputs", "input");
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private RecipeJsonIngredients() {}

    public static List<IngredientRef> fallback(List<IngredientRef> live, String rawJson) {
        if (!live.isEmpty() || rawJson == null) {
            return live;
        }
        JsonElement recipe;
        try {
            recipe = JsonParser.parseString(rawJson);
        } catch (JsonParseException ignored) {
            return List.of();
        }
        List<IngredientRef> ingredients = new ArrayList<>();
        if (recipe.isJsonObject()) {
            JsonObject object = recipe.getAsJsonObject();
            if (object.has("pattern") && object.get("pattern").isJsonArray()
                    && object.has("key") && object.get("key").isJsonObject()) {
                var keys = object.getAsJsonObject("key");
                for (var row : object.getAsJsonArray("pattern")) {
                    if (!row.isJsonPrimitive() || !row.getAsJsonPrimitive().isString()) continue;
                    for (char symbol : row.getAsString().toCharArray()) {
                        if (symbol != ' ') collect(keys.get(String.valueOf(symbol)), ingredients);
                    }
                }
            } else {
                for (String field : List.of("ingredients", "ingredient", "inputs", "input", "material",
                        "template", "base", "addition")) collect(object.get(field), ingredients);
            }
        }
        return ingredients;
    }

    private static void collect(JsonElement json, List<IngredientRef> ingredients) {
        if (json == null) return;
        if (json.isJsonArray()) {
            json.getAsJsonArray().forEach(value -> collect(value, ingredients));
        } else if (json.isJsonObject()) {
            JsonObject object = json.getAsJsonObject();
            JsonElement count = object.get("count");
            int amount = count != null && count.isJsonPrimitive() && count.getAsJsonPrimitive().isNumber()
                    ? Math.max(1, count.getAsInt()) : 1;
            add(object.get("item"), "item", amount, ingredients);
            add(object.get("tag"), "tag", amount, ingredients);
            for (String field : INPUTS) {
                if (object.has(field)) {
                    collect(object.get(field), ingredients);
                }
            }
        } else if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
            add(json, json.getAsString().startsWith("#") ? "tag" : "item", 1, ingredients);
        }
    }

    private static void add(JsonElement value, String kind, int count, List<IngredientRef> ingredients) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            return;
        }
        String id = value.getAsString();
        if (kind.equals("tag") && id.startsWith("#")) {
            id = id.substring(1);
        }
        if (!id.contains(":")) {
            id = "minecraft:" + id;
        }
        if (ID.matcher(id).matches()) {
            ingredients.add(new IngredientRef(kind, id, count));
        }
    }
}
