package dev.lasu.matchpatch.core.model;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/** JSON file precedence, independent of recipe conditions and subsequent script edits. */
public final class RecipeSources {
    private RecipeSources() {}

    /** Keep Minecraft's low-to-high stack order. Never open a resource or retain a reference to a pack. */
    public static <R> Map<String, List<String>> overrides(String directory, Map<?, List<R>> stacks,
                                                          Function<R, String> packId) {
        var result = new TreeMap<String, List<String>>();
        String prefix = directory + "/";
        stacks.forEach((location, stack) -> {
            if (stack.size() < 2) return;
            String file = location.toString();
            int start = file.indexOf(':') + 1;
            int end = file.length() - ".json".length();
            if (start <= 1 || !file.startsWith(prefix, start) || !file.endsWith(".json")
                    || start + prefix.length() >= end) return;
            String recipe = file.substring(0, start) + file.substring(start + prefix.length(), end);
            result.put(recipe, stack.stream().map(packId).toList());
        });
        return Collections.unmodifiableMap(result);
    }
}
