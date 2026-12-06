package dev.lasu.matchpatch.core.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record RegistrySnapshot(
        String mcVersion, String loader, String tagNamespace, String generatedAt,
        List<ModInfo> mods, List<ItemInfo> items, Map<String, List<String>> tags,
        List<RecipeInfo> recipes) {

    public RegistrySnapshot {
        mods = List.copyOf(mods);
        items = List.copyOf(items);
        var tagCopy = new LinkedHashMap<String, List<String>>();
        tags.forEach((tag, members) -> tagCopy.put(tag, List.copyOf(members)));
        tags = Collections.unmodifiableMap(tagCopy);
        recipes = List.copyOf(recipes);
    }
}
