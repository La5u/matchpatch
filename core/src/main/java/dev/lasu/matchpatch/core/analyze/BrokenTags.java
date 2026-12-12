package dev.lasu.matchpatch.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Finds item tags that Minecraft refused to load because a required entry names a missing item or tag, e.g. a
 * Pam's addon listing {@code pamhc2foodcore:saltitem} without Pam's core installed. Such a tag is empty, and anything
 * added to it is lost too, until a pack replaces it with the same entries marked optional.
 */
public final class BrokenTags {
    /** Tag repairs Match &amp; Patch wrote carry this key so later scans see the mod data underneath. */
    public static final String MARKER = "matchpatch";

    private BrokenTags() {}

    private record Entry(String id, boolean required) {}

    /**
     * @param rawFiles tag id to the JSON of each file defining it, lowest pack priority first
     * @return each broken tag mapped to its entries ("#ns:tag" for nested tags)
     */
    public static Map<String, List<String>> find(Map<String, List<String>> rawFiles, Set<String> itemIds) {
        return find(rawFiles, itemIds, null);
    }

    /** Keep declared nested tag edges separately from flattened live membership. */
    public static Map<String, List<String>> find(Map<String, List<String>> rawFiles, Set<String> itemIds,
                                                  Map<String, List<String>> nestedTags) {
        Map<String, List<Entry>> entries = new HashMap<>();
        rawFiles.forEach((tag, files) -> {
            List<Entry> merged = merge(files);
            if (merged != null) {
                entries.put(tag, merged);
                if (nestedTags != null) {
                    var children = merged.stream().map(Entry::id).filter(id -> id.startsWith("#")).distinct().toList();
                    if (!children.isEmpty()) nestedTags.put(tag, children);
                }
            }
        });
        Map<String, Boolean> broken = new HashMap<>();
        Map<String, List<String>> result = new TreeMap<>();
        for (String tag : entries.keySet()) {
            if (isBroken(tag, entries, itemIds, broken, new HashSet<>())) {
                result.put(tag, entries.get(tag).stream().map(Entry::id).distinct().toList());
            }
        }
        return result;
    }

    private static List<Entry> merge(List<String> files) {
        List<Entry> merged = new ArrayList<>();
        boolean any = false;
        for (String raw : files) {
            JsonObject file;
            try {
                file = JsonParser.parseString(raw).getAsJsonObject();
            } catch (RuntimeException e) {
                continue;
            }
            if (file.has(MARKER)) {
                continue;
            }
            any = true;
            if (file.has("replace") && file.get("replace").getAsBoolean()) {
                merged.clear();
            }
            if (!file.has("values") || !file.get("values").isJsonArray()) {
                continue;
            }
            for (JsonElement value : file.getAsJsonArray("values")) {
                if (value.isJsonPrimitive()) {
                    merged.add(new Entry(value.getAsString(), true));
                } else if (value.isJsonObject() && value.getAsJsonObject().has("id")) {
                    JsonObject object = value.getAsJsonObject();
                    boolean required = !object.has("required") || object.get("required").getAsBoolean();
                    merged.add(new Entry(object.get("id").getAsString(), required));
                }
            }
        }
        return any ? merged : null;
    }

    private static boolean isBroken(String tag, Map<String, List<Entry>> entries, Set<String> itemIds,
                                    Map<String, Boolean> memo, Set<String> visiting) {
        Boolean known = memo.get(tag);
        if (known != null) {
            return known;
        }
        List<Entry> values = entries.get(tag);
        if (values == null || !visiting.add(tag)) {
            // Unknown here or cyclic: Minecraft fails cycles anyway, so don't claim we can fix them.
            return values == null;
        }
        boolean broken = false;
        for (Entry entry : values) {
            if (!entry.required()) {
                continue;
            }
            if (entry.id().startsWith("#")) {
                broken |= isBroken(entry.id().substring(1), entries, itemIds, memo, visiting);
            } else {
                broken |= !itemIds.contains(entry.id());
            }
        }
        visiting.remove(tag);
        memo.put(tag, broken);
        return broken;
    }

    /** The broken tags a repair of {@code tag} must also repair, {@code tag} first. */
    public static Set<String> closure(String tag, Map<String, List<String>> broken) {
        Set<String> result = new java.util.LinkedHashSet<>();
        var queue = new ArrayList<>(List.of(tag));
        while (!queue.isEmpty()) {
            String next = queue.remove(queue.size() - 1);
            List<String> values = broken.get(next);
            if (values == null || !result.add(next)) {
                continue;
            }
            values.stream().filter(value -> value.startsWith("#")).map(value -> value.substring(1)).forEach(queue::add);
        }
        return result;
    }
}
