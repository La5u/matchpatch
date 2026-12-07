package dev.lasu.matchpatch.core.export;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class DatapackExporter {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]+");
    private static final Pattern RESOURCE_PATH = Pattern.compile("[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*");
    private static final Set<String> OUTPUT_KEYS = Set.of("result", "results", "output", "outputs");
    private static final Set<String> NON_INGREDIENT_KEYS = Set.of(
            "container", "remainder", "transitionalItem", "transitional_item",
            "components", "nbt", "conditions", "forge:conditions", "neoforge:conditions",
            "type", "pattern", "group", "category", "description", "tag"
    );

    private static final Set<String> INPUT_KEYS = Set.of("ingredients", "ingredient", "inputs", "input", "key",
            "base", "addition", "template", "ingredient1", "ingredient2");

    private DatapackExporter() {}

    public static Map<String, String> export(RegistrySnapshot snapshot, PatchPlan plan) {
        if (!snapshot.mcVersion().equals(plan.mcVersion())) {
            throw new IllegalArgumentException("The patch plan targets a different Minecraft version");
        }
        boolean modern = switch (plan.mcVersion()) {
            case "1.20.1" -> false;
            case "1.21.1" -> true;
            default -> throw new IllegalArgumentException("Unsupported Minecraft version " + plan.mcVersion());
        };

        Map<String, String> files = new LinkedHashMap<>();
        JsonObject metadata = new JsonObject();
        JsonObject pack = new JsonObject();
        pack.addProperty("pack_format", modern ? 48 : 15);
        pack.addProperty("description", plan.packName() == null ? "Match & Patch generated pack" : plan.packName());
        metadata.add("pack", pack);
        files.put("pack.mcmeta", json(metadata));

        addTags(plan, modern, files);
        Set<String> removals = Set.copyOf(plan.recipeRemovals());
        rewrittenRecipes(snapshot, plan).forEach((id, recipe) ->
                files.put(resourceFile(id, modern ? "recipe" : "recipes"), json(recipe)));
        if (!removals.isEmpty()) {
            String loader = snapshot.loader();
            if (!(modern ? "neoforge" : "forge").equalsIgnoreCase(loader)) {
                throw new IllegalArgumentException("Recipe removal is unsupported on " + loader);
            }
            JsonObject disabled = new JsonObject();
            JsonObject condition = new JsonObject();
            condition.addProperty("type", modern ? "neoforge:false" : "forge:false");
            JsonArray conditions = new JsonArray();
            conditions.add(condition);
            disabled.add(modern ? "neoforge:conditions" : "conditions", conditions);
            for (String id : new LinkedHashSet<>(plan.recipeRemovals())) {
                files.put(resourceFile(id, modern ? "recipe" : "recipes"), json(disabled));
            }
        }
        for (PatchPlan.CustomConversion conversion : plan.customConversions()) {
            String path = resourceFile(conversion.id(), modern ? "recipe" : "recipes");
            if (files.putIfAbsent(path, json(conversionRecipe(conversion, modern))) != null) {
                throw new IllegalArgumentException("Multiple recipes target " + conversion.id());
            }
        }
        return Collections.unmodifiableMap(files);
    }

    private static void addTags(PatchPlan plan, boolean modern, Map<String, String> files) {
        Map<String, Set<String>> valuesByPath = new LinkedHashMap<>();
        for (PatchPlan.TagAddition addition : plan.tagAdditions()) {
            String path = resourceFile(withoutTagPrefix(addition.tag()), modern ? "tags/item" : "tags/items");
            for (String item : addition.items()) {
                resourceFile(item.startsWith("#") ? withoutTagPrefix(item) : item, "value");
                valuesByPath.computeIfAbsent(path, key -> new LinkedHashSet<>()).add(item);
            }
        }
        valuesByPath.forEach((path, values) -> {
            JsonObject tag = new JsonObject();
            tag.addProperty("replace", false);
            JsonArray entries = new JsonArray();
            for (String value : values) {
                JsonObject entry = new JsonObject();
                entry.addProperty("id", value);
                entry.addProperty("required", false);
                entries.add(entry);
            }
            tag.add("values", entries);
            files.put(path, json(tag));
        });
    }

    public static Map<String, JsonObject> rewrittenRecipes(RegistrySnapshot snapshot, PatchPlan plan) {
        if (plan.recipeRewrites().isEmpty()) {
            return Map.of();
        }
        boolean modern = "1.21.1".equals(snapshot.mcVersion());
        Set<String> removals = Set.copyOf(plan.recipeRemovals());
        Map<String, RecipeInfo> recipes = new HashMap<>();
        for (RecipeInfo recipe : snapshot.recipes()) {
            recipes.put(recipe.id(), recipe);
        }
        Map<String, JsonObject> changedRecipes = new LinkedHashMap<>();
        for (PatchPlan.RecipeRewrite rewrite : plan.recipeRewrites()) {
            if (removals.contains(rewrite.recipeId())) {
                continue;
            }
            RecipeInfo original = recipes.get(rewrite.recipeId());
            if (original == null) {
                throw new IllegalArgumentException("Unknown recipe " + rewrite.recipeId());
            }
            if (!original.rewritable()) {
                continue;
            }
            try {
                JsonObject recipe = changedRecipes.computeIfAbsent(original.id(), key -> parseRecipe(original));
                String toTag = withoutTagPrefix(rewrite.toTag());
                resourceFile(toTag, "tag");
                if (rewriteItems(recipe, rewrite.fromItem(), toTag, false) == 0) {
                    throw new IllegalArgumentException("No ingredient matching " + rewrite.fromItem() + " in the source JSON");
                }
                if (rewrite.outputCountOverride() != null) {
                    checkCount(rewrite.outputCountOverride());
                    overrideCount(recipe, original, rewrite.outputCountOverride(), modern);
                }
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Cannot rewrite recipe " + original.id() + ": " + ex.getMessage(), ex);
            }
        }
        return changedRecipes;
    }

    private static JsonObject parseRecipe(RecipeInfo recipe) {
        if (recipe.rawJson() != null) {
            try {
                JsonElement parsed = JsonParser.parseString(recipe.rawJson());
                if (parsed.isJsonObject()) {
                    return parsed.getAsJsonObject();
                }
            } catch (JsonParseException ex) {
                throw new IllegalArgumentException("Invalid raw JSON for recipe " + recipe.id(), ex);
            }
        }
        throw new IllegalArgumentException("Missing recipe JSON object for " + recipe.id());
    }

    private static int rewriteItems(JsonElement element, String fromItem, String toTag, boolean input) {
        int count = 0;
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            for (int i = 0; i < array.size(); i++) {
                JsonElement value = array.get(i);
                if (input && matchesItem(value, fromItem)) {
                    array.set(i, tagSelector(toTag));
                    count++;
                } else {
                    count += rewriteItems(value, fromItem, toTag, input);
                }
            }
        } else if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            if (matchesItem(object.get("item"), fromItem)) {
                object.remove("item");
                object.addProperty("tag", toTag);
                count++;
            }
            for (var entry : object.entrySet()) {
                String field = entry.getKey();
                if (OUTPUT_KEYS.contains(field) || NON_INGREDIENT_KEYS.contains(field)) {
                    continue;
                }
                boolean selector = input || INPUT_KEYS.contains(field);
                if (selector && matchesItem(entry.getValue(), fromItem)) {
                    entry.setValue(tagSelector(toTag));
                    count++;
                } else {
                    count += rewriteItems(entry.getValue(), fromItem, toTag, selector);
                }
            }
        }
        return count;
    }

    private static boolean matchesItem(JsonElement value, String fromItem) {
        String item = stringValue(value);
        return item != null && (item.equals(fromItem) || (item.indexOf(':') < 0 && ("minecraft:" + item).equals(fromItem)));
    }

    private static JsonObject tagSelector(String tag) {
        JsonObject selector = new JsonObject();
        selector.addProperty("tag", tag);
        return selector;
    }

    public static List<String> rewriteWarnings(RegistrySnapshot snapshot, PatchPlan plan) {
        Set<String> missing = snapshot.recipes().stream().filter(recipe -> !recipe.rewritable())
                .map(RecipeInfo::id).collect(Collectors.toSet());
        Set<String> removals = Set.copyOf(plan.recipeRemovals());
        return plan.recipeRewrites().stream().map(PatchPlan.RecipeRewrite::recipeId).distinct()
                .filter(id -> missing.contains(id) && !removals.contains(id))
                .map(id -> "Skipped recipe " + id + " because it has no source JSON. Use a manual removal or edit its source script.")
                .toList();
    }

    private static void overrideCount(JsonObject recipe, RecipeInfo original, int count, boolean modern) {
        for (var entry : recipe.entrySet()) {
            if (!OUTPUT_KEYS.contains(entry.getKey())) {
                continue;
            }
            JsonElement value = entry.getValue();
            if (value.isJsonObject()) {
                value.getAsJsonObject().addProperty("count", count);
                return;
            }
            if (value.isJsonArray()) {
                JsonObject stack = primaryStack(value.getAsJsonArray(), original.resultItem());
                if (stack != null) {
                    stack.addProperty("count", count);
                    return;
                }
            }
            String item = stringValue(value);
            if (item != null) {
                if (!modern && "minecraft:stonecutting".equals(original.type())) {
                    recipe.addProperty("count", count);
                } else {
                    recipe.add(entry.getKey(), stack(item, count, modern));
                }
                return;
            }
        }
        throw new IllegalArgumentException("Cannot override the output count for recipe " + original.id());
    }

    private static JsonObject primaryStack(JsonArray outputs, String resultItem) {
        JsonObject first = null;
        for (JsonElement value : outputs) {
            if (value.isJsonObject()) {
                JsonObject stack = value.getAsJsonObject();
                if (stack.has("fluid") || stack.has("amount")) {
                    continue;
                }
                String item = outputItem(stack);
                if (item != null) {
                    if (item.equals(resultItem)) {
                        return stack;
                    }
                    if (first == null) {
                        first = stack;
                    }
                }
            }
        }
        return first;
    }

    private static String outputItem(JsonObject stack) {
        if (stack.has("id")) {
            return stringValue(stack.get("id"));
        }
        JsonElement item = stack.get("item");
        // Create 6 still accepts the older wrapper with a nested single-item stack.
        return item != null && item.isJsonObject()
                ? stringValue(item.getAsJsonObject().get("id"))
                : stringValue(item);
    }

    public static JsonObject conversionRecipe(PatchPlan.CustomConversion conversion, boolean modern) {
        checkCount(conversion.outputCount());
        JsonObject ingredient = new JsonObject();
        ingredient.addProperty("item", conversion.inputItem());
        JsonArray ingredients = new JsonArray();
        ingredients.add(ingredient);
        JsonObject recipe = new JsonObject();
        recipe.addProperty("type", "minecraft:crafting_shapeless");
        recipe.add("ingredients", ingredients);
        recipe.add("result", stack(conversion.outputItem(), conversion.outputCount(), modern));
        return recipe;
    }

    private static JsonObject stack(String item, int count, boolean modern) {
        JsonObject stack = new JsonObject();
        stack.addProperty(modern ? "id" : "item", item);
        stack.addProperty("count", count);
        return stack;
    }

    static void checkCount(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("Output count must be positive");
        }
    }

    static String withoutTagPrefix(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing tag ID");
        }
        return id.startsWith("#") ? id.substring(1) : id;
    }

    private static String stringValue(JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString() : null;
    }

    static String resourceFile(String id, String directory) {
        if (id == null) {
            throw new IllegalArgumentException("Missing resource ID");
        }
        int separator = id.indexOf(':');
        String namespace = separator < 0 ? "minecraft" : id.substring(0, separator);
        String path = id.substring(separator + 1);
        if (!NAMESPACE.matcher(namespace).matches() || namespace.equals(".") || namespace.equals("..")
                || !RESOURCE_PATH.matcher(path).matches()
                || Arrays.stream(path.split("/")).anyMatch(part -> part.equals(".") || part.equals(".."))) {
            throw new IllegalArgumentException("Invalid resource ID " + id);
        }
        return "data/" + namespace + "/" + directory + "/" + path + ".json";
    }

    static String json(JsonObject object) {
        return JSON.toJson(object) + "\n";
    }

    public static void writeToDirectory(Path dir, Map<String, String> files) throws IOException {
        Path root = Files.createDirectories(dir).toRealPath();
        Map<Path, String> targets = new LinkedHashMap<>();
        for (var entry : files.entrySet()) {
            Path relative = Path.of(entry.getKey());
            if (relative.isAbsolute() || relative.normalize().toString().isEmpty()
                    || relative.normalize().startsWith("..") || !relative.equals(relative.normalize())) {
                throw new IllegalArgumentException("Invalid datapack file path " + entry.getKey());
            }
            Path target = root.resolve(relative);
            for (Path path = target; !path.equals(root); path = path.getParent()) {
                if (Files.isSymbolicLink(path)) {
                    throw new IOException("Datapack path contains a symbolic link " + path);
                }
            }
            if (targets.putIfAbsent(target, entry.getValue()) != null) {
                throw new IllegalArgumentException("Multiple files target " + target);
            }
        }
        for (var entry : targets.entrySet()) {
            Path target = entry.getKey();
            Files.createDirectories(target.getParent());
            Path temporary = Files.createTempFile(target.getParent(), ".matchpatch-", ".tmp");
            try {
                Files.writeString(temporary, entry.getValue());
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }
}
