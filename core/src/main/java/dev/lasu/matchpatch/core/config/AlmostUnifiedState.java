package dev.lasu.matchpatch.core.config;

import java.util.List;

public record AlmostUnifiedState(boolean installed, boolean fileExists, List<String> modPriorities,
                                 List<String> ignoredTags, List<String> ignoredItems) {
    public AlmostUnifiedState {
        modPriorities = copy(modPriorities);
        ignoredTags = copy(ignoredTags);
        ignoredItems = copy(ignoredItems);
    }

    private static List<String> copy(List<String> values) {
        return values == null ? List.of() : List.copyOf(values);
    }
}
