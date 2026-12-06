package dev.lasu.compatlens.core.analyze;

import dev.lasu.compatlens.core.model.ItemInfo;
import dev.lasu.compatlens.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static dev.lasu.compatlens.core.analyze.IngredientCategory.*;

public final class DuplicateNameDetector {
    private static final Map<String, String> NAME_ALIASES = Map.ofEntries(
            Map.entry("wheat_flour", "flour"),
            Map.entry("flour_from_wheat", "flour"),
            Map.entry("sea_salt", "salt"),
            Map.entry("table_salt", "salt"),
            Map.entry("maize", "corn"),
            Map.entry("sweet_corn", "corn"),
            Map.entry("rice_grain", "rice"),
            Map.entry("wheat_dough", "dough")
    );
    private static final Set<String> GENERIC_TAGS = Set.of(
            "all", "all_items", "item", "items", "food", "foods", "edible", "ingredients",
            "crop", "crops", "cooking_ingredients", "produce", "animal_foods", "drinks",
            "blocks", "storage_blocks", "materials", "tools", "armor", "decorations", "furniture",
            "seeds", "flowers", "planks", "logs", "logs_that_burn", "leaves", "saplings"
    );
    private static final Set<String> CROPS = Set.of("corn", "onion", "tomato", "rice");

    public static List<DuplicateGroup> detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static List<DuplicateGroup> detect(RegistrySnapshot snapshot, TagIndex index) {
        Map<String, List<ItemInfo>> byName = new TreeMap<>();
        for (ItemInfo item : snapshot.items()) {
            if (ItemNames.modded(item)) {
                String name = duplicateName(item);
                if (!name.isEmpty()) {
                    byName.computeIfAbsent(name, key -> new ArrayList<>()).add(item);
                }
            }
        }

        var groups = new ArrayList<DuplicateGroup>();
        byName.forEach((name, items) -> {
            if (items.stream().map(ItemInfo::modId).distinct().limit(2).count() < 2) {
                return;
            }
            Set<String> sharedTags = new TreeSet<>(index.tags(items.get(0).id()));
            for (int i = 1; i < items.size() && !sharedTags.isEmpty(); i++) {
                sharedTags.retainAll(index.tags(items.get(i).id()));
            }
            if (sharedTags.stream().allMatch(DuplicateNameDetector::isGeneric)) {
                List<DuplicateGroup.Item> members = items.stream()
                        .sorted(Comparator.comparing(ItemInfo::id))
                        .map(item -> new DuplicateGroup.Item(item.id(), item.modId(), item.displayName()))
                        .toList();
                groups.add(new DuplicateGroup("dup:" + name, name,
                        suggestedTag(name, snapshot.tagNamespace()), members, List.copyOf(sharedTags)));
            }
        });
        return List.copyOf(groups);
    }

    private static String duplicateName(ItemInfo item) {
        String path = ItemNames.normalize(ItemNames.basename(item.id()));
        String display = ItemNames.normalize(item.displayName());
        String displayName = item.displayName();
        if (display.isEmpty() || (displayName.indexOf(' ') < 0 && displayName.indexOf('.') >= 0)) {
            return NAME_ALIASES.getOrDefault(path, path);
        }
        return NAME_ALIASES.getOrDefault(display, display);
    }

    private static boolean isGeneric(String tag) {
        return GENERIC_TAGS.contains(ItemNames.basename(tag));
    }

    private static String suggestedTag(String name, String namespace) {
        return switch (name) {
            case "flour" -> FLOUR.tag(namespace);
            case "salt" -> SALT.tag(namespace);
            case "cheese" -> CHEESE.tag(namespace);
            case "dough" -> DOUGH.tag(namespace);
            case "butter" -> namespace + (namespace.equals("c") ? ":foods/butter" : ":butter");
            default -> namespace + (CROPS.contains(name) ? ":crops/" : ":") + name.replaceAll("[^a-z0-9_]", "");
        };
    }
}
