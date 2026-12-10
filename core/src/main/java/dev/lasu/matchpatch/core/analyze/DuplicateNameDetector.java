package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static dev.lasu.matchpatch.core.analyze.IngredientCategory.*;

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
            "seeds", "flowers", "planks", "logs", "logs_that_burn", "leaves", "saplings",
            "fruits", "vegetables", "grains"
    );
    private static final Set<String> AMBIGUOUS_NAMES = Set.of(
            "key", "icon", "frame", "bucket", "hammer", "chisel", "straw", "spell_book", "stove", "radio"
    );
    private static final Pattern HOST_SPECIFIC = ItemNames.tokens("spawn_eggs?|upgrades?|banner_patterns?");
    // Same-material gear from two mods is reported through the material itself (c:gems/ruby); a tag per
    // sword or helmet is not a convention any recipe uses.
    private static final Pattern GEAR = Pattern.compile(
            "_(sword|axe|pickaxe|shovel|hoe|paxel|hammer|helmet|chestplate|leggings|boots|horse_armor)$");
    private static final Pattern DISC_ID = Pattern.compile("^music_disc_|_disc$");
    private static final Set<String> CROPS = Set.of("corn", "onion", "tomato", "rice");

    public static List<DuplicateGroup> detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static List<DuplicateGroup> detect(RegistrySnapshot snapshot, TagIndex index) {
        return detect(snapshot, index, false);
    }

    static List<DuplicateGroup> detect(RegistrySnapshot snapshot, TagIndex index, boolean includeShared) {
        Map<String, Map<Boolean, List<ItemInfo>>> byName = new TreeMap<>();
        Map<String, ConventionalMaterialForm> forms = new HashMap<>();
        // A form found for one mod's item (pixelmon:ruby_block next to pixelmon:ruby) also applies to another
        // mod's identically named item whose siblings are named differently (mythicupgrades:ruby_block).
        Map<String, ConventionalMaterialForm> formByName = new HashMap<>();
        for (ItemInfo item : snapshot.items()) {
            var form = ItemNames.modded(item) ? ConventionalMaterialForm.detect(item, index) : null;
            if (form != null) formByName.putIfAbsent(form.name(), form);
        }
        for (ItemInfo item : snapshot.items()) {
            if (ItemNames.modded(item)) {
                var form = ConventionalMaterialForm.detect(item, index);
                if (form == null && !item.isFood()) {
                    var shared = formByName.get(duplicateName(item));
                    if (shared != null && (shared.family().equals("storage_blocks") || shared.family().equals("ores"))
                            == item.isBlockItem()) {
                        form = shared;
                    }
                }
                String name = form == null ? duplicateName(item) : form.name();
                String key = form == null ? name : form.path();
                String path = ItemNames.basename(item.id());
                if (!name.isEmpty() && !AMBIGUOUS_NAMES.contains(name)
                        && !HOST_SPECIFIC.matcher(name).find()
                        && !HOST_SPECIFIC.matcher(path).find()
                        && !DISC_ID.matcher(path).find()
                        && !GEAR.matcher(path).find()
                        && !index.tags(item.id()).contains("minecraft:music_discs")) {
                    boolean block = item.isBlockItem() && !item.isFood();
                    if (form != null) {
                        forms.put(key, form);
                    }
                    byName.computeIfAbsent(key, ignored -> new HashMap<>())
                            .computeIfAbsent(block, ignored -> new ArrayList<>()).add(item);
                }
            }
        }

        Map<String, Integer> tagSizes = new HashMap<>();
        for (String id : index.taggedItems()) {
            for (String tag : index.tags(id)) {
                tagSizes.merge(tag, 1, Integer::sum);
            }
        }
        var groups = new ArrayList<DuplicateGroup>();
        byName.forEach((key, types) -> {
            var form = forms.get(key);
            String name = form == null ? key : form.name();
            var candidates = types.values().stream()
                    .filter(items -> items.stream().map(ItemInfo::modId).distinct().limit(2).count() == 2)
                    .toList();
            // Two different forms with viable groups would require distinct suggested tags.
            if (candidates.size() != 1) {
                return;
            }
            List<ItemInfo> items = candidates.get(0);
            Set<String> sharedTags = new TreeSet<>(index.tags(items.get(0).id()));
            for (int i = 1; i < items.size() && !sharedTags.isEmpty(); i++) {
                sharedTags.retainAll(index.tags(items.get(i).id()));
            }
            String tag = form == null ? suggestedTag(name, snapshot.tagNamespace(), items, index)
                    : form.tag(snapshot.tagNamespace());
            String existing = form == null
                    ? sharedTags.stream().filter(shared -> isSpecific(shared, name, items.size(), tagSizes))
                            .sorted(Comparator.comparing(shared -> !shared.equals(tag))).findFirst().orElse(null)
                    : sharedTags.contains(tag) ? tag : null;
            if (existing == null || includeShared) {
                List<DuplicateGroup.Item> members = items.stream()
                        .sorted(Comparator.comparing(ItemInfo::id))
                        .map(item -> new DuplicateGroup.Item(item.id(), item.modId(), item.displayName()))
                        .toList();
                groups.add(new DuplicateGroup("dup:" + key, name, existing == null ? tag : existing, members, List.copyOf(sharedTags)));
            }
        });
        return List.copyOf(groups);
    }

    private static String duplicateName(ItemInfo item) {
        String path = ItemNames.normalize(ItemNames.basename(item.id()));
        return NAME_ALIASES.getOrDefault(path, path);
    }

    private static boolean isSpecific(String tag, String name, int groupSize, Map<String, Integer> tagSizes) {
        String leaf = ItemNames.basename(tag);
        if (GENERIC_TAGS.contains(leaf)) {
            return false;
        }
        // A shared gameplay tag can span many unrelated items, such as Quark's seed pouch contents.
        if (tagSizes.get(tag) == groupSize || leaf.equals(name) || leaf.equals(name + "s")) {
            return true;
        }
        String path = ItemNames.path(tag);
        int separator = path.lastIndexOf('/');
        if (separator < 0) {
            return false;
        }
        String family = ItemNames.basename(path.substring(0, separator));
        return family.endsWith("s") && name.equals(leaf + "_" + family.substring(0, family.length() - 1));
    }

    private static String suggestedTag(String name, String namespace, List<ItemInfo> items, TagIndex index) {
        String cropTag = namespace + ":crops/" + name;
        return switch (name) {
            case "flour" -> FLOUR.tag(namespace);
            case "salt" -> SALT.tag(namespace);
            case "cheese" -> CHEESE.tag(namespace);
            case "dough" -> DOUGH.tag(namespace);
            case "butter" -> namespace + (namespace.equals("c") ? ":foods/butter" : ":butter");
            default -> CROPS.contains(name) || items.stream().anyMatch(item -> index.tags(item.id()).contains(cropTag))
                    ? cropTag : namespace + ":" + name.replaceAll("[^a-z0-9_]", "");
        };
    }
}
