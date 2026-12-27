package dev.lasu.matchpatch.core.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Item selectors only. Use the same paths to find and replace inputs, never a recursive search for matching IDs. */
public final class RecipeJsonIngredients {
    private static final List<String> INPUTS = List.of("ingredients", "ingredient", "inputs", "input",
            "material", "template", "base", "addition", "ingredient1", "ingredient2", "first_ingredient", "second_ingredient",
            "itemInput", "itemInputs", "inputItem", "item_input", "item_inputs", "mainInput", "extraInput");
    private static final Set<String> SIMPLE_KEYS = Set.of("item", "tag", "count");
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private RecipeJsonIngredients() {}

    public static List<IngredientRef> fallback(List<IngredientRef> live, String rawJson) {
        if (rawJson == null || (!live.isEmpty() && !(rawJson.contains("mekanism:") && rawJson.contains("\"amount\"")))) {
            return live;
        }
        try {
            var json = JsonParser.parseString(rawJson);
            if (!json.isJsonObject()) return live;
            var source = json.getAsJsonObject();
            if (live.isEmpty()) return items(source);
            // Some machines expose the selector to Minecraft but keep its quantity in a separate wrapper.
            var input = MachineItems.input(source, string(source.get("type")));
            if (input == null || input.count() == 1) return live;
            return live.stream().map(ref -> ref.count() == 1 && contains(input.selector(),
                    ("tag".equals(ref.kind()) ? "#" : "") + ref.value())
                    ? new IngredientRef(ref.kind(), ref.value(), input.count()) : ref).toList();
        } catch (JsonParseException ignored) {
            return List.of();
        }
    }

    public static List<IngredientRef> items(JsonObject recipe) {
        var items = new ArrayList<IngredientRef>();
        visit(recipe, true, (ref, replace) -> items.add(ref));
        return items;
    }

    public static int replace(JsonObject recipe, String from, JsonElement replacement) {
        int[] changed = {0};
        visit(recipe, false, (ref, replace) -> {
            if (matches(ref, from)) {
                replace.accept(replacement.deepCopy());
                changed[0]++;
            }
        });
        return changed[0];
    }

    private interface Visitor {
        void found(IngredientRef ref, Consumer<JsonElement> replace);
    }

    private static void visit(JsonObject recipe, boolean repeatSymbols, Visitor visitor) {
        var input = MachineItems.input(recipe, string(recipe.get("type")));
        if (input != null) {
            collect(input.selector(), value -> input.owner().add(input.key(), value),
                    (ref, replace) -> visitor.found(new IngredientRef(ref.kind(), ref.value(), input.count()), replace));
            return;
        }
        if (recipe.has("pattern") && recipe.get("pattern").isJsonArray()
                && recipe.has("key") && recipe.get("key").isJsonObject()) {
            var keys = recipe.getAsJsonObject("key");
            var seen = new HashSet<Character>();
            for (var row : recipe.getAsJsonArray("pattern")) {
                if (string(row) == null) continue;
                for (char symbol : row.getAsString().toCharArray()) {
                    if (symbol != ' ' && (repeatSymbols || seen.add(symbol))) {
                        field(keys, String.valueOf(symbol), visitor);
                    }
                }
            }
        } else if (recipe.has("key") && recipe.get("key").isJsonObject()) {
            var keys = recipe.getAsJsonObject("key");
            for (String symbol : keys.keySet()) field(keys, symbol, visitor);
        } else {
            for (String key : INPUTS) field(recipe, key, visitor);
        }
        if ("create:sequenced_assembly".equals(string(recipe.get("type")))
                && recipe.has("sequence") && recipe.get("sequence").isJsonArray()) {
            for (var step : recipe.getAsJsonArray("sequence")) {
                if (step.isJsonObject()) visit(step.getAsJsonObject(), repeatSymbols, visitor);
            }
        }
    }

    private static void field(JsonObject object, String field, Visitor visitor) {
        if (object.has(field)) collect(object.get(field), value -> object.add(field, value), visitor);
    }

    private static void collect(JsonElement json, Consumer<JsonElement> replace, Visitor visitor) {
        if (json.isJsonArray()) {
            var options = json.getAsJsonArray();
            for (int i = 0; i < options.size(); i++) {
                int index = i;
                collect(options.get(i), value -> options.set(index, value), visitor);
            }
        } else if (json.isJsonObject()) {
            JsonObject object = json.getAsJsonObject();
            // The input of e.g. a thermo plant can contain separate item and fluid objects.
            if (object.has("item") && object.get("item").isJsonObject() && !object.has("type")
                    && !object.has("amount") && !object.has("Amount")) {
                field(object, "item", visitor);
                return;
            }
            if (nonItem(object)) return;
            if (object.has("type")) {
                String type = string(object.get("type"));
                if ("neoforge:compound".equals(type) || "forge:compound".equals(type)) {
                    field(object, "children", visitor);
                }
                return;
            }
            if (object.has("item") || object.has("tag")) {
                if (!SIMPLE_KEYS.containsAll(object.keySet()) || object.has("tag") == object.has("item")) return;
                String key = object.has("tag") ? "tag" : "item";
                int count = 1;
                if (object.has("count")) {
                    var value = object.get("count");
                    if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return;
                    count = Math.max(1, value.getAsInt());
                }
                var ref = ref(string(object.get(key)), key.equals("tag"), count);
                if (ref != null) visitor.found(ref, value -> {
                    // Preserve the enclosing stack and its quantity, even for string selector versions.
                    object.remove(key);
                    if (value.isJsonObject()) {
                        value.getAsJsonObject().entrySet().forEach(e -> object.add(e.getKey(), e.getValue()));
                    } else {
                        String id = value.getAsString();
                        if (id.startsWith("#")) object.addProperty("tag", id.substring(1));
                        else object.addProperty("item", id);
                    }
                });
                return;
            }
            for (String key : INPUTS) field(object, key, visitor);
        } else {
            String id = string(json);
            if (id == null) return;
            var ref = ref(id, id.startsWith("#"), 1);
            if (ref != null) visitor.found(ref, replace);
        }
    }

    /** Fluid, chemical and other measured selectors can share an ID or a tag name with an item. */
    public static boolean nonItem(JsonObject object) {
        return object.has("fluid") || object.has("fluidTag") || object.has("fluid_tag") || object.has("fluids")
                || object.has("FluidName") || object.has("Amount")
                || (object.has("amount") && !object.has("ingredient"));
    }

    /** A slot replacement replaces the whole selector. It must not discard quantities or predicates. */
    public static boolean simpleSlot(JsonElement value) {
        if (value == null) return true;
        if (value.isJsonArray()) return !value.getAsJsonArray().isEmpty()
                && value.getAsJsonArray().asList().stream().allMatch(RecipeJsonIngredients::simpleSlot);
        if (!value.isJsonObject()) return string(value) != null;
        var object = value.getAsJsonObject();
        return object.size() == 1 && (string(object.get("item")) != null || string(object.get("tag")) != null);
    }

    public static boolean canAppendItem(JsonObject recipe) {
        String type = string(recipe.get("type"));
        return !"create:filling".equals(type) && !"create:emptying".equals(type)
                && recipe.has("ingredients") && recipe.get("ingredients").isJsonArray()
                && recipe.getAsJsonArray("ingredients").asList().stream().allMatch(RecipeJsonIngredients::simpleSlot);
    }

    public static boolean contains(JsonElement value, String from) {
        if (value == null) return false;
        boolean[] found = {false};
        collect(value, ignored -> {}, (ref, replace) -> found[0] |= matches(ref, from));
        return found[0];
    }

    private static boolean matches(IngredientRef candidate, String from) {
        return from != null && candidate.equals(ref(from, from.startsWith("#"), candidate.count()));
    }

    private static IngredientRef ref(String id, boolean tag, int count) {
        if (id == null) return null;
        if (tag && id.startsWith("#")) id = id.substring(1);
        if (!id.contains(":")) id = "minecraft:" + id;
        return ID.matcher(id).matches() ? new IngredientRef(tag ? "tag" : "item", id, count) : null;
    }

    private static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }
}
