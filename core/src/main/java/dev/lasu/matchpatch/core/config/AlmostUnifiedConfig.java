package dev.lasu.matchpatch.core.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.export.DatapackExporter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class AlmostUnifiedConfig {
    /** Almost Unified for Minecraft 1.20.1. */
    public static final String UNIFY_FILE = "almostunified/unify.json";
    /** Almost Unified for Minecraft 1.21.1, which no longer reads unify.json. */
    public static final String MATERIALS_FILE = "almostunified/unification/materials.json";
    // Unknown fields may hold nulls, which Gson drops by default.
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();

    private enum Field {
        MOD_PRIORITIES("modPriorities", "mod_priorities"),
        IGNORED_TAGS("ignoredTags", "ignored_tags"),
        IGNORED_ITEMS("ignoredItems", "ignored_items");

        private final String camel;
        private final String snake;

        Field(String camel, String snake) {
            this.camel = camel;
            this.snake = snake;
        }

        String key(JsonObject json, boolean snakeCase) {
            String preferred = snakeCase ? snake : camel;
            String other = snakeCase ? camel : snake;
            return !json.has(preferred) && json.has(other) ? other : preferred;
        }
    }

    private AlmostUnifiedConfig() {}

    public static AlmostUnifiedState read(Path configDir, boolean installed) throws IOException {
        String name = fileName(configDir);
        Path file = configDir.resolve(name);
        if (!Files.exists(file)) {
            return new AlmostUnifiedState(installed, false, List.of(), List.of(), List.of());
        }
        JsonObject json = load(file);
        boolean snakeCase = snakeCase(json, name);
        return new AlmostUnifiedState(installed, true, strings(json, Field.MOD_PRIORITIES, snakeCase),
                strings(json, Field.IGNORED_TAGS, snakeCase), strings(json, Field.IGNORED_ITEMS, snakeCase));
    }

    public static void applyEdits(Path configDir, AlmostUnifiedEdits edits) throws IOException {
        if (edits == null || edits.isEmpty()) {
            return;
        }
        String name = fileName(configDir);
        Path file = configDir.resolve(name);
        boolean exists = Files.exists(file);
        JsonObject json = exists ? load(file) : new JsonObject();
        boolean snakeCase = snakeCase(json, name);
        boolean changed = replace(json, Field.MOD_PRIORITIES, snakeCase, edits.modPriorities());
        changed |= replace(json, Field.IGNORED_TAGS, snakeCase, edits.ignoredTags());
        if (changed) {
            DatapackExporter.writeToDirectory(configDir, Map.of(name, JSON.toJson(json) + "\n"));
        }
    }

    private static String fileName(Path configDir) {
        // Only 1.21.1 creates the materials file, so a unify.json next to it is a leftover from an older version.
        return Files.exists(configDir.resolve(MATERIALS_FILE)) ? MATERIALS_FILE : UNIFY_FILE;
    }

    private static JsonObject load(Path file) throws IOException {
        try {
            JsonElement json = JsonParser.parseString(Files.readString(file));
            if (json.isJsonObject()) {
                return json.getAsJsonObject();
            }
        } catch (JsonParseException e) {
            throw new IOException("Invalid Almost Unified config " + file, e);
        }
        throw new IOException("Invalid Almost Unified config " + file + ": expected a JSON object");
    }

    private static boolean snakeCase(JsonObject json, String fileName) {
        boolean snake = json.keySet().stream().anyMatch(key -> key.contains("_"));
        boolean camel = json.keySet().stream().anyMatch(key -> key.chars().anyMatch(Character::isUpperCase));
        return snake == camel ? fileName.equals(MATERIALS_FILE) : snake;
    }

    private static List<String> strings(JsonObject json, Field field, boolean snakeCase) {
        JsonElement value = json.get(field.key(json, snakeCase));
        var result = new ArrayList<String>();
        if (value != null && value.isJsonArray()) {
            for (JsonElement element : value.getAsJsonArray()) {
                if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                    result.add(element.getAsString());
                }
            }
        }
        return result;
    }

    private static boolean replace(JsonObject json, Field field, boolean snakeCase, List<String> values) {
        if (values == null) {
            return false;
        }
        var array = new JsonArray();
        values.forEach(array::add);
        String key = field.key(json, snakeCase);
        if (array.equals(json.get(key))) {
            return false;
        }
        json.add(key, array);
        return true;
    }
}
