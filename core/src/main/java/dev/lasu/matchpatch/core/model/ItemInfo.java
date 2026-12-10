package dev.lasu.matchpatch.core.model;

import java.util.List;

public record ItemInfo(
        String id, String modId, String displayName, boolean isFood,
        int nutrition, double saturation, boolean isBlockItem, List<String> tags, int maxStackSize) {

    public ItemInfo {
        tags = List.copyOf(tags);
        // Older snapshots have no stack size; 0 means unknown.
        if (maxStackSize <= 0) maxStackSize = 64;
    }

    public ItemInfo(String id, String modId, String displayName, boolean isFood,
                    int nutrition, double saturation, boolean isBlockItem, List<String> tags) {
        this(id, modId, displayName, isFood, nutrition, saturation, isBlockItem, tags, 64);
    }
}
