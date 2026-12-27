package dev.lasu.matchpatch.core.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Server fluid registry. A bucket is just a display icon, never the fluid's identity. */
public record FluidCatalog(Map<String, String> buckets, Map<String, List<String>> tags) {
    public static final FluidCatalog UNKNOWN = new FluidCatalog(Map.of(), Map.of());

    public FluidCatalog {
        buckets = Map.copyOf(buckets);
        var resolved = new LinkedHashMap<String, List<String>>();
        for (var entry : tags.entrySet()) resolved.put(entry.getKey(), List.copyOf(entry.getValue()));
        tags = Map.copyOf(resolved);
    }

    public boolean available() {
        return !buckets.isEmpty();
    }

    public boolean contains(String selector) {
        if (selector == null) return false;
        if (selector.startsWith("#")) {
            return tags.getOrDefault(selector.substring(1), List.of()).stream().anyMatch(this::fluid);
        }
        return fluid(selector);
    }

    private boolean fluid(String id) {
        return !"minecraft:empty".equals(id) && buckets.containsKey(id);
    }

    public String icon(String selector) {
        if (selector == null) return null;
        if (!selector.startsWith("#")) return buckets.get(selector);
        for (String id : tags.getOrDefault(selector.substring(1), List.of())) {
            String bucket = buckets.get(id);
            if (bucket != null && !bucket.equals("minecraft:air")) return bucket;
        }
        return null;
    }
}
