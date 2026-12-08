package dev.lasu.matchpatch.core.config;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record EveryCompatEdits(Map<String, Map<String, Boolean>> woodTypeToggles,
                               Map<String, Map<String, Boolean>> entryToggles) {
    public EveryCompatEdits {
        woodTypeToggles = copy(woodTypeToggles);
        entryToggles = copy(entryToggles);
    }

    public static EveryCompatEdits empty() {
        return new EveryCompatEdits(Map.of(), Map.of());
    }

    public boolean isEmpty() {
        return woodTypeToggles.isEmpty() && entryToggles.isEmpty();
    }

    /** Keeps file order and drops the nulls and empty groups that JSON clients can send. */
    static Map<String, Map<String, Boolean>> copy(Map<String, Map<String, Boolean>> source) {
        var result = new LinkedHashMap<String, Map<String, Boolean>>();
        if (source != null) {
            source.forEach((mod, toggles) -> {
                if (mod == null || toggles == null) {
                    return;
                }
                var values = new LinkedHashMap<String, Boolean>();
                toggles.forEach((name, enabled) -> {
                    if (name != null && enabled != null) {
                        values.put(name, enabled);
                    }
                });
                if (!values.isEmpty()) {
                    result.put(mod, Collections.unmodifiableMap(values));
                }
            });
        }
        return Collections.unmodifiableMap(result);
    }
}
