package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

final class TagIndex {
    private final Set<String> itemIds = new HashSet<>();
    private final Map<String, Set<String>> itemTags = new HashMap<>();

    TagIndex(RegistrySnapshot snapshot) {
        Map<String, Set<String>> parentTags = new HashMap<>();
        for (ItemInfo item : snapshot.items()) {
            itemIds.add(item.id());
            for (String tag : item.tags()) {
                add(item.id(), stripHash(tag));
            }
        }
        snapshot.tags().forEach((rawTag, members) -> {
            String tag = stripHash(rawTag);
            for (String member : members) {
                if (member.startsWith("#")) {
                    parentTags.computeIfAbsent(stripHash(member), key -> new TreeSet<>()).add(tag);
                } else {
                    add(member, tag);
                }
            }
        });

        if (!parentTags.isEmpty()) {
            itemTags.values().forEach(tags -> {
                var pending = new ArrayDeque<>(tags);
                while (!pending.isEmpty()) {
                    for (String parent : parentTags.getOrDefault(pending.removeFirst(), Set.of())) {
                        if (tags.add(parent)) {
                            pending.addLast(parent);
                        }
                    }
                }
            });
        }
    }

    Set<String> itemIds() {
        return itemIds;
    }

    Set<String> tags(String itemId) {
        return itemTags.getOrDefault(itemId, Set.of());
    }

    Set<String> taggedItems() {
        return itemTags.keySet();
    }

    private void add(String item, String tag) {
        itemTags.computeIfAbsent(item, key -> new TreeSet<>()).add(tag);
    }

    private static String stripHash(String tag) {
        return tag.startsWith("#") ? tag.substring(1) : tag;
    }
}
