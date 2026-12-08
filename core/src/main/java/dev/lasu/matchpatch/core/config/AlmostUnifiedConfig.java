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

    /** Tag folders Almost Unified's default config unifies (forge:/c: ingots/iron etc.). */
    private static final java.util.Set<String> UNIFIABLE_FOLDERS = java.util.Set.of(
            "ingots", "nuggets", "dusts", "small_dusts", "tiny_dusts", "ores", "raw_materials", "raw_blocks",
            "plates", "gears", "rods", "wires", "gems", "storage_blocks", "crushed_ores", "crushed_raw_materials");
    /** Bare material tags (no folder) that Almost Unified also unifies. */
    private static final java.util.Set<String> UNIFIABLE_BARE = java.util.Set.of(
            "silicon", "coal", "charcoal", "sulfur", "saltpeter", "coal_coke", "salt", "bitumen", "cinnabar",
            "niter", "sawdust", "rubber", "plastic", "silicon_wafers", "fluorite", "apatite");

    private AlmostUnifiedConfig() {}

    /**
     * True only for standard resource/material tags (e.g. {@code forge:ingots/iron}, {@code c:silicon}) that
     * Almost Unified actually unifies; false for furniture or other tags such as {@code forge:acacia_chair}.
     */
    public static boolean isUnifiableTag(String tag) {
        if (tag == null) {
            return false;
        }
        String id = tag.startsWith("#") ? tag.substring(1) : tag;
        int colon = id.indexOf(':');
        if (colon <= 0) {
            return false;
        }
        String namespace = id.substring(0, colon);
        if (!namespace.equals("forge") && !namespace.equals("c") && !namespace.equals("neoforge")) {
            return false;
        }
        String path = id.substring(colon + 1);
        int slash = path.indexOf('/');
        if (slash < 0) {
            return UNIFIABLE_BARE.contains(path);
        }
        String material = path.substring(slash + 1);
        return UNIFIABLE_FOLDERS.contains(path.substring(0, slash)) && !material.isEmpty() && !material.contains("/");
    }

    /** Auto-detects the file: materials.json when it exists, otherwise unify.json. Prefer the 3-arg overload. */
    public static AlmostUnifiedState read(Path configDir, boolean installed) throws IOException {
        return read(configDir, installed, fileName(configDir));
    }

    /**
     * @param modern121 true on Minecraft 1.21.1, where only {@link #MATERIALS_FILE} is read;
     *                  false on 1.20.1, where only {@link #UNIFY_FILE} is read.
     */
    public static AlmostUnifiedState read(Path configDir, boolean installed, boolean modern121) throws IOException {
        return read(configDir, installed, modern121 ? MATERIALS_FILE : UNIFY_FILE);
    }

    private static AlmostUnifiedState read(Path configDir, boolean installed, String name) throws IOException {
        Path file = configDir.resolve(name);
        if (!Files.exists(file)) {
            return new AlmostUnifiedState(installed, false, List.of(), List.of(), List.of());
        }
        JsonObject json = load(file);
        boolean snakeCase = snakeCase(json, name);
        return new AlmostUnifiedState(installed, true, strings(json, Field.MOD_PRIORITIES, snakeCase),
                strings(json, Field.IGNORED_TAGS, snakeCase), strings(json, Field.IGNORED_ITEMS, snakeCase));
    }

    /** Auto-detects the file like {@link #read(Path, boolean)}. Prefer the 3-arg overload. */
    public static void applyEdits(Path configDir, AlmostUnifiedEdits edits) throws IOException {
        applyEdits(configDir, edits, fileName(configDir));
    }

    /**
     * @param modern121 true on Minecraft 1.21.1: writes only {@link #MATERIALS_FILE} with snake_case keys
     *                  and never touches unify.json, which that version ignores.
     */
    public static void applyEdits(Path configDir, AlmostUnifiedEdits edits, boolean modern121) throws IOException {
        applyEdits(configDir, edits, modern121 ? MATERIALS_FILE : UNIFY_FILE);
    }

    private static void applyEdits(Path configDir, AlmostUnifiedEdits edits, String name) throws IOException {
        if (edits == null || edits.isEmpty()) {
            return;
        }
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

    /**
     * Returns a copy of {@code currentPriorities} with {@code preferredMod} placed directly after "minecraft".
     * "minecraft" always leads (it is added when missing), so preferring a mod never replaces vanilla items
     * pack-wide. A null, blank or "minecraft" mod only enforces that lead.
     */
    public static List<String> preferMod(List<String> currentPriorities, String preferredMod) {
        var result = new ArrayList<String>();
        result.add("minecraft");
        if (preferredMod != null && !preferredMod.isBlank() && !"minecraft".equals(preferredMod)) {
            result.add(preferredMod);
        }
        if (currentPriorities != null) {
            currentPriorities.stream().filter(mod -> mod != null && !result.contains(mod)).forEach(result::add);
        }
        return result;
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
