package dev.lasu.matchpatch.core.config;

import java.util.List;
import java.util.Objects;

/** A null field is unchanged. An empty list clears the setting. */
public record AlmostUnifiedEdits(List<String> modPriorities, List<String> ignoredTags) {
    public AlmostUnifiedEdits {
        modPriorities = copy(modPriorities);
        ignoredTags = copy(ignoredTags);
    }

    public static AlmostUnifiedEdits empty() {
        return new AlmostUnifiedEdits(null, null);
    }

    public boolean isEmpty() {
        return modPriorities == null && ignoredTags == null;
    }

    private static List<String> copy(List<String> values) {
        return values == null ? null : values.stream().filter(Objects::nonNull).toList();
    }
}
