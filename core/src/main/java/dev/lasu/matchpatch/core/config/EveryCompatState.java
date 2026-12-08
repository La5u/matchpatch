package dev.lasu.matchpatch.core.config;

import java.util.Map;

public record EveryCompatState(boolean installed, boolean fileExists,
                               Map<String, Map<String, Boolean>> woodTypes,
                               Map<String, Map<String, Boolean>> entries) {
    public EveryCompatState {
        woodTypes = EveryCompatEdits.copy(woodTypes);
        entries = EveryCompatEdits.copy(entries);
    }
}
