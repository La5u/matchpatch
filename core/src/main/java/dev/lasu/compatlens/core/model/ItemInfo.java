package dev.lasu.compatlens.core.model;

import java.util.List;

public record ItemInfo(
        String id, String modId, String displayName, boolean isFood,
        int nutrition, double saturation, boolean isBlockItem, List<String> tags) {

    public ItemInfo {
        tags = List.copyOf(tags);
    }
}
