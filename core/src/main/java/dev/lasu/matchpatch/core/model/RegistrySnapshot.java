package dev.lasu.matchpatch.core.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record RegistrySnapshot(
        String mcVersion, String loader, String tagNamespace, String generatedAt,
        List<ModInfo> mods, List<ItemInfo> items, Map<String, List<String>> tags,
        List<RecipeInfo> recipes, List<String> skippedRecipes, List<String> warnings,
        Map<String, List<String>> brokenTags, Map<String, List<String>> nestedTags, FluidCatalog fluids) {

    public RegistrySnapshot {
        mods = List.copyOf(mods);
        items = List.copyOf(items);
        var tagCopy = new LinkedHashMap<String, List<String>>();
        tags.forEach((tag, members) -> tagCopy.put(tag, List.copyOf(members)));
        tags = Collections.unmodifiableMap(tagCopy);
        recipes = List.copyOf(recipes);
        skippedRecipes = skippedRecipes == null ? List.of() : List.copyOf(skippedRecipes);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        var brokenCopy = new LinkedHashMap<String, List<String>>();
        if (brokenTags != null) {
            brokenTags.forEach((tag, values) -> brokenCopy.put(tag, List.copyOf(values)));
        }
        brokenTags = Collections.unmodifiableMap(brokenCopy);
        var nestedCopy = new LinkedHashMap<String, List<String>>();
        if (nestedTags != null) nestedTags.forEach((key, values) -> nestedCopy.put(key, List.copyOf(values)));
        nestedTags = Collections.unmodifiableMap(nestedCopy);
        fluids = fluids == null ? FluidCatalog.UNKNOWN : fluids;
    }

    public RegistrySnapshot(String mcVersion, String loader, String tagNamespace, String generatedAt,
                            List<ModInfo> mods, List<ItemInfo> items, Map<String, List<String>> tags,
                            List<RecipeInfo> recipes, List<String> skippedRecipes, List<String> warnings,
                            Map<String, List<String>> brokenTags, Map<String, List<String>> nestedTags) {
        this(mcVersion, loader, tagNamespace, generatedAt, mods, items, tags, recipes, skippedRecipes, warnings,
                brokenTags, nestedTags, FluidCatalog.UNKNOWN);
    }

    public RegistrySnapshot(String mcVersion, String loader, String tagNamespace, String generatedAt,
                            List<ModInfo> mods, List<ItemInfo> items, Map<String, List<String>> tags,
                            List<RecipeInfo> recipes, List<String> skippedRecipes, List<String> warnings,
                            Map<String, List<String>> brokenTags) {
        this(mcVersion, loader, tagNamespace, generatedAt, mods, items, tags, recipes, skippedRecipes, warnings,
                brokenTags, Map.of());
    }

    /** Without broken tags (item tags Minecraft could not load because of a missing reference). */
    public RegistrySnapshot(String mcVersion, String loader, String tagNamespace, String generatedAt,
                            List<ModInfo> mods, List<ItemInfo> items, Map<String, List<String>> tags,
                            List<RecipeInfo> recipes, List<String> skippedRecipes, List<String> warnings) {
        this(mcVersion, loader, tagNamespace, generatedAt, mods, items, tags, recipes, skippedRecipes, warnings, Map.of());
    }

    public RegistrySnapshot(String mcVersion, String loader, String tagNamespace, String generatedAt,
                            List<ModInfo> mods, List<ItemInfo> items, Map<String, List<String>> tags,
                            List<RecipeInfo> recipes) {
        this(mcVersion, loader, tagNamespace, generatedAt, mods, items, tags, recipes, List.of(), List.of());
    }

    public boolean kubejsInstalled() {
        return mods.stream().anyMatch(mod -> "kubejs".equals(mod.modId()));
    }
}
