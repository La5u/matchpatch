package dev.lasu.matchpatch.core.export;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.lasu.matchpatch.core.analyze.BrokenTags;
import dev.lasu.matchpatch.core.analyze.RecipeConditions;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.model.MinecraftVersion;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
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
            "base", "addition", "template", "material", "ingredient1", "ingredient2");

    private DatapackExporter() {}

    public static Map<String, String> export(RegistrySnapshot snapshot, PatchPlan plan) {
        if (!snapshot.mcVersion().equals(plan.mcVersion())) {
            throw new IllegalArgumentException("The patch plan targets a different Minecraft version");
        }
        var version = MinecraftVersion.of(plan.mcVersion());
        boolean neoForge = version == MinecraftVersion.V1_21_1;

        Map<String, String> files = new LinkedHashMap<>();
        JsonObject metadata = new JsonObject();
        JsonObject pack = new JsonObject();
        version.packFormat(pack);
        pack.addProperty("description", plan.packName() == null ? "Match & Patch generated pack" : plan.packName());
        metadata.add("pack", pack);
        files.put("pack.mcmeta", json(metadata));

        addTags(snapshot, plan, version, files);
        Set<String> removals = Set.copyOf(plan.recipeRemovals());
        rewrittenRecipes(snapshot, plan).forEach((id, recipe) ->
                files.put(resourceFile(id, version.recipes), json(recipe)));
        if (!removals.isEmpty()) {
            String loader = snapshot.loader();
            JsonObject disabled = new JsonObject();
            if ("fabric".equalsIgnoreCase(loader)) {
                JsonObject condition = new JsonObject();
                condition.addProperty("condition", "fabric:all_mods_loaded");
                JsonArray values = new JsonArray();
                values.add("matchpatch_disabled_recipe");
                condition.add("values", values);
                JsonArray conditions = new JsonArray();
                conditions.add(condition);
                disabled.add("fabric:load_conditions", conditions);
            } else if (version != MinecraftVersion.V26_2 && (neoForge ? "neoforge" : "forge").equalsIgnoreCase(loader)) {
                JsonObject condition = new JsonObject();
                condition.addProperty("type", neoForge ? "neoforge:false" : "forge:false");
                JsonArray conditions = new JsonArray();
                conditions.add(condition);
                disabled.add(neoForge ? "neoforge:conditions" : "conditions", conditions);
            } else {
                throw new IllegalArgumentException("Recipe removal is unsupported on " + loader);
            }
            for (String id : new LinkedHashSet<>(plan.recipeRemovals())) {
                files.put(resourceFile(id, version.recipes), json(disabled));
            }
        }
        for (PatchPlan.CustomConversion conversion : plan.customConversions()) {
            String path = resourceFile(conversion.id(), version.recipes);
            if (files.putIfAbsent(path, json(conversionRecipe(conversion, version))) != null) {
                throw new IllegalArgumentException("Multiple recipes target " + conversion.id());
            }
        }
        return Collections.unmodifiableMap(files);
    }

    private static void addTags(RegistrySnapshot snapshot, PatchPlan plan, MinecraftVersion version, Map<String, String> files) {
        addTags(tagChanges(snapshot, plan), version, files, false);
    }

    static void addTags(TagChanges changes, MinecraftVersion version, Map<String, String> files, boolean repairsOnly) {
        String folder = version.itemTags;
        Set<String> repairs = changes.repairs();
        changes.values().forEach((tag, values) -> {
            if (repairsOnly && !repairs.contains(tag)) return;
            JsonObject json = new JsonObject();
            json.addProperty("replace", repairs.contains(tag));
            if (repairs.contains(tag)) {
                json.addProperty(BrokenTags.MARKER, true);
            }
            JsonArray entries = new JsonArray();
            for (String value : values) {
                JsonObject entry = new JsonObject();
                entry.addProperty("id", value);
                entry.addProperty("required", false);
                entries.add(entry);
            }
            json.add("values", entries);
            files.put(resourceFile(tag, folder), json(json));
        });
    }

    public record TagChanges(Map<String, Set<String>> values, Set<String> repairs) {}

    /** Exact tag entries written by a datapack, including replacement files for broken tags. */
    public static TagChanges tagChanges(RegistrySnapshot snapshot, PatchPlan plan) {
        String folder = MinecraftVersion.of(snapshot.mcVersion()).itemTags;
        Map<String, Set<String>> valuesByTag = new LinkedHashMap<>();
        for (PatchPlan.TagAddition addition : plan.tagAdditions()) {
            String tag = qualify(withoutTagPrefix(addition.tag()));
            resourceFile(tag, folder);
            for (String item : addition.items()) {
                resourceFile(item.startsWith("#") ? withoutTagPrefix(item) : item, "value");
                valuesByTag.computeIfAbsent(tag, key -> new LinkedHashSet<>()).add(item);
            }
        }
        // A tag with a dangling required entry fails to load as a whole, taking our additions with it. Replace it
        // (and the broken tags it includes) with the same entries made optional.
        Set<String> repairs = new LinkedHashSet<>();
        valuesByTag.keySet().forEach(tag -> repairs.addAll(BrokenTags.closure(tag, snapshot.brokenTags())));
        for (String tag : repairs) {
            var values = new LinkedHashSet<>(snapshot.brokenTags().get(tag));
            values.addAll(valuesByTag.getOrDefault(tag, Set.of()));
            valuesByTag.put(tag, values);
        }
        return new TagChanges(valuesByTag, repairs);
    }

    private static final Set<String> COOKING_TYPES = Set.of("minecraft:smelting", "minecraft:blasting",
            "minecraft:smoking", "minecraft:campfire_cooking");

    /**
     * Vanilla cooking recipes always make one item: 1.20.1 reads {@code result} as a bare item id and 1.21.1 drops
     * the count silently. Forge and NeoForge patch the serializer to read one.
     */
    public static boolean outputCountEditable(String recipeType, String loader) {
        return !COOKING_TYPES.contains(recipeType) || "forge".equals(loader) || "neoforge".equals(loader);
    }

    public static Map<String, JsonObject> rewrittenRecipes(RegistrySnapshot snapshot, PatchPlan plan) {
        if (plan.recipeRewrites().isEmpty()) {
            return Map.of();
        }
        var version = MinecraftVersion.of(snapshot.mcVersion());
        Set<String> removals = Set.copyOf(plan.recipeRemovals());
        Map<String, RecipeInfo> recipes = new HashMap<>();
        for (RecipeInfo recipe : snapshot.recipes()) {
            recipes.put(recipe.id(), recipe);
        }
        Map<String, List<PatchPlan.RecipeRewrite>> byRecipe = new LinkedHashMap<>();
        for (var rewrite : plan.recipeRewrites()) {
            if (removals.contains(rewrite.recipeId())) continue;
            RecipeInfo original = recipes.get(rewrite.recipeId());
            if (original == null) throw new IllegalArgumentException("Unknown recipe " + rewrite.recipeId());
            if (original.rewritable()) {
                byRecipe.computeIfAbsent(original.id(), key -> new ArrayList<>()).add(rewrite);
            }
        }

        Map<String, Integer> stacks = new HashMap<>();
        snapshot.items().forEach(item -> stacks.put(item.id(), item.maxStackSize()));
        Map<String, JsonObject> changedRecipes = new LinkedHashMap<>();
        var conditions = new RecipeConditions(snapshot);
        byRecipe.forEach((id, rewrites) -> {
            RecipeInfo original = recipes.get(id);
            try {
                JsonObject recipe = parseRecipe(original);
                JsonObject active = conditions.editableRecipe(recipe, original.type());
                if (active == null) {
                    throw new IllegalArgumentException("Cannot determine the active conditional recipe");
                }
                JsonObject source = active.deepCopy();
                for (var rewrite : rewrites) {
                    if (rewrite.slotIndex() == null && rewrite.hasInput()
                            && rewriteItems(active, rewrite.fromItem(), selector(rewrite, version), false) == 0) {
                        throw new IllegalArgumentException("No ingredient matching " + rewrite.fromItem() + " in the source JSON");
                    }
                    if (rewrite.outputCountOverride() != null) {
                        checkCount(rewrite.outputCountOverride());
                        if (!outputCountEditable(original.type(), snapshot.loader())
                                && rewrite.outputCountOverride() != original.resultCount()) {
                            throw new IllegalArgumentException(original.type() + " recipes always make "
                                    + original.resultCount() + " on " + snapshot.loader());
                        }
                        int limit = stacks.getOrDefault(original.resultItem(), 64);
                        if (rewrite.outputCountOverride() > Math.max(limit, original.resultCount())) {
                            throw new IllegalArgumentException(original.resultItem() + " stacks to " + limit
                                    + ", so the recipe cannot make " + rewrite.outputCountOverride());
                        }
                        overrideCount(active, original, rewrite.outputCountOverride(), version);
                    } else if (!rewrite.hasInput()) {
                        throw new IllegalArgumentException("Missing ingredient or output count");
                    }
                }
                rewrites.stream().filter(rewrite -> rewrite.slotIndex() != null)
                        .sorted(Comparator.comparingInt(PatchPlan.RecipeRewrite::slotIndex))
                        .forEach(rewrite -> rewriteSlot(active, source, rewrite, version));
                changedRecipes.put(id, recipe);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Cannot rewrite recipe " + id + ": " + ex.getMessage(), ex);
            }
        });
        return changedRecipes;
    }

    private static void rewriteSlot(JsonObject recipe, JsonObject source, PatchPlan.RecipeRewrite rewrite, MinecraftVersion version) {
        int slot = rewrite.slotIndex();
        if (slot < 0 || slot >= 9) throw new IllegalArgumentException("Invalid input slot " + slot);
        JsonElement replacement = selector(rewrite, version);
        if (source.has("pattern") && source.has("key")) {
            rewriteShapedSlot(recipe, source, rewrite, replacement);
        } else if (source.has("ingredients") && source.get("ingredients").isJsonArray()) {
            JsonArray original = source.getAsJsonArray("ingredients");
            JsonArray ingredients = recipe.getAsJsonArray("ingredients");
            if (original.size() > 9) throw new IllegalArgumentException("Recipe has more than nine inputs");
            checkSlotSource(slot < original.size() ? original.get(slot) : null, rewrite);
            if (slot < original.size()) ingredients.set(slot, replacement);
            else ingredients.add(replacement);
        } else if (slot == 4 && source.has("ingredient")) {
            checkSlotSource(source.get("ingredient"), rewrite);
            recipe.add("ingredient", replacement);
        } else {
            throw new IllegalArgumentException("No editable input slot " + (slot + 1));
        }
    }

    private static void rewriteShapedSlot(JsonObject recipe, JsonObject source, PatchPlan.RecipeRewrite rewrite,
                                          JsonElement replacement) {
        int x = rewrite.slotIndex() % 3;
        int y = rewrite.slotIndex() / 3;
        JsonArray original = source.getAsJsonArray("pattern");
        String sourceRow = y < original.size() ? original.get(y).getAsString() : "";
        String originalSymbol = x < sourceRow.length() ? sourceRow.substring(x, x + 1) : " ";
        checkSlotSource(source.getAsJsonObject("key").get(originalSymbol), rewrite);

        JsonArray pattern = recipe.getAsJsonArray("pattern");
        JsonObject keys = recipe.getAsJsonObject("key");
        int width = Math.max(x + 1, pattern.get(0).getAsString().length());
        if (width > 3 || pattern.size() > 3) throw new IllegalArgumentException("Recipe pattern exceeds 3x3");
        while (pattern.size() <= y) pattern.add("");
        String row = pattern.get(y).getAsString();
        String symbol = x < row.length() ? row.substring(x, x + 1) : " ";
        long uses = 0;
        for (JsonElement line : pattern) uses += line.getAsString().chars().filter(c -> c == symbol.charAt(0)).count();
        String editSymbol = symbol;
        if (" ".equals(symbol) || uses > 1) {
            for (char c = 'A'; c <= 'Z'; c++) {
                editSymbol = String.valueOf(c);
                if (!keys.has(editSymbol)) break;
            }
        }
        for (int i = 0; i < pattern.size(); i++) {
            String current = pattern.get(i).getAsString();
            current += " ".repeat(width - current.length());
            pattern.set(i, new JsonPrimitive(i == y
                    ? current.substring(0, x) + editSymbol + current.substring(x + 1) : current));
        }
        keys.add(editSymbol, replacement);
    }

    private static void checkSlotSource(JsonElement ingredient, PatchPlan.RecipeRewrite rewrite) {
        String from = rewrite.fromItem();
        if (from == null || from.isBlank()) {
            if (ingredient == null || ingredient.isJsonNull()) return;
        } else if (ingredient != null) {
            JsonArray candidates = new JsonArray();
            candidates.add(ingredient.deepCopy());
            if (rewriteItems(candidates, from, new JsonObject(), true) > 0) return;
        }
        throw new IllegalArgumentException("Input slot " + (rewrite.slotIndex() + 1) + " no longer matches " + from);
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

    private static int rewriteItems(JsonElement element, String from, JsonElement replacement, boolean input) {
        int count = 0;
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            for (int i = 0; i < array.size(); i++) {
                JsonElement value = array.get(i);
                if (input && matchesSelector(value, from)) {
                    array.set(i, replacement.deepCopy());
                    count++;
                } else {
                    count += rewriteItems(value, from, replacement, input);
                }
            }
        } else if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            String key = from.startsWith("#") ? "tag" : "item";
            if (matchesId(object.get(key), from.startsWith("#") ? from.substring(1) : from)) {
                object.remove(key);
                if (replacement.isJsonObject()) {
                    replacement.getAsJsonObject().entrySet().forEach(entry -> object.add(entry.getKey(), entry.getValue()));
                } else {
                    String target = replacement.getAsString();
                    boolean tag = target.startsWith("#");
                    object.addProperty(tag ? "tag" : "item", tag ? target.substring(1) : target);
                }
                count++;
            }
            for (var entry : object.entrySet()) {
                String field = entry.getKey();
                if (field.equals("item") || OUTPUT_KEYS.contains(field) || NON_INGREDIENT_KEYS.contains(field)) {
                    continue;
                }
                boolean selector = input || INPUT_KEYS.contains(field);
                if (selector && matchesSelector(entry.getValue(), from)) {
                    entry.setValue(replacement.deepCopy());
                    count++;
                } else {
                    count += rewriteItems(entry.getValue(), from, replacement, selector);
                }
            }
        }
        return count;
    }

    private static boolean matchesSelector(JsonElement value, String from) {
        String id = stringValue(value);
        return id != null && id.startsWith("#") == from.startsWith("#")
                && matchesId(value, from);
    }

    private static boolean matchesId(JsonElement value, String from) {
        String id = stringValue(value);
        if (id == null) return false;
        String normalized = id.startsWith("#") ? "#" + qualify(id.substring(1)) : qualify(id);
        return id.equals(from) || normalized.equals(from);
    }

    private static String qualify(String id) {
        return id.indexOf(':') < 0 ? "minecraft:" + id : id;
    }

    private static JsonElement selector(PatchPlan.RecipeRewrite rewrite, MinecraftVersion version) {
        String target = rewrite.replacement();
        boolean tag = target.startsWith("#");
        String id = tag ? target.substring(1) : target;
        resourceFile(id, tag ? "tag" : "item");
        if (version.stringIngredients) return new JsonPrimitive(target);
        JsonObject selector = new JsonObject();
        selector.addProperty(tag ? "tag" : "item", id);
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

    private static void overrideCount(JsonObject recipe, RecipeInfo original, int count, MinecraftVersion version) {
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
                if (version == MinecraftVersion.V1_20_1 && "minecraft:stonecutting".equals(original.type())) {
                    recipe.addProperty("count", count);
                } else {
                    recipe.add(entry.getKey(), stack(item, count, version));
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

    public static JsonObject conversionRecipe(PatchPlan.CustomConversion conversion, MinecraftVersion version) {
        checkCount(conversion.outputCount());
        JsonObject ingredient = new JsonObject();
        ingredient.addProperty("item", conversion.inputItem());
        JsonArray ingredients = new JsonArray();
        ingredients.add(version.stringIngredients ? new JsonPrimitive(conversion.inputItem()) : ingredient);
        JsonObject recipe = new JsonObject();
        recipe.addProperty("type", "minecraft:crafting_shapeless");
        recipe.add("ingredients", ingredients);
        recipe.add("result", stack(conversion.outputItem(), conversion.outputCount(), version));
        return recipe;
    }

    private static JsonObject stack(String item, int count, MinecraftVersion version) {
        JsonObject stack = new JsonObject();
        stack.addProperty(version.stackId, item);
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
