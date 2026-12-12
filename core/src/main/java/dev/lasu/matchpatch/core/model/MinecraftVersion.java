package dev.lasu.matchpatch.core.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Data formats are explicit. Unknown versions must never inherit an older writer. */
public enum MinecraftVersion {
    V1_20_1("1.20.1", 15, null, "recipes", "tags/items", "item", false),
    V1_21_1("1.21.1", 48, null, "recipe", "tags/item", "id", false),
    V26_2("26.2", 107, 1, "recipe", "tags/item", "id", true);

    public final String version, recipes, itemTags, stackId;
    public final boolean stringIngredients;
    private final int major;
    private final Integer minor;

    MinecraftVersion(String version, int major, Integer minor, String recipes, String itemTags,
                     String stackId, boolean stringIngredients) {
        this.version = version;
        this.major = major;
        this.minor = minor;
        this.recipes = recipes;
        this.itemTags = itemTags;
        this.stackId = stackId;
        this.stringIngredients = stringIngredients;
    }

    public static MinecraftVersion of(String version) {
        for (var profile : values()) if (profile.version.equals(version)) return profile;
        throw new IllegalArgumentException("Unsupported Minecraft version " + version);
    }

    public void packFormat(JsonObject pack) {
        if (minor == null) {
            pack.addProperty("pack_format", major);
        } else {
            var format = new JsonArray();
            format.add(major);
            format.add(minor);
            pack.add("min_format", format);
            pack.add("max_format", format.deepCopy());
        }
    }
}
