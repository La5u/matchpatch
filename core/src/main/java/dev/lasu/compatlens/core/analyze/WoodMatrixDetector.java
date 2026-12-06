package dev.lasu.compatlens.core.analyze;

import dev.lasu.compatlens.core.model.ItemInfo;
import dev.lasu.compatlens.core.model.ModInfo;
import dev.lasu.compatlens.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class WoodMatrixDetector {
    private static final Pattern PLANK_NAME = Pattern.compile("^(.+)_planks?$");
    private static final Pattern PLANK_PREFIX = Pattern.compile("^planks?_(.+)$");
    private static final Pattern FURNITURE = ItemNames.tokens(
            "chairs?|tables?|shel(?:f|ves)|bookshel(?:f|ves)|cabinets?|pillars?|benches?|"
                    + "bench|fences?|doors?|bridges?|beds?|stools?");

    public static WoodMatrix detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static WoodMatrix detect(RegistrySnapshot snapshot, TagIndex index) {
        Map<String, WoodMatrix.WoodSet> woodSets = findWoodSets(snapshot, index);
        Map<String, String> modNames = new HashMap<>();
        for (ModInfo mod : snapshot.mods()) {
            modNames.put(mod.modId(), mod.name());
        }

        Map<String, List<ItemInfo>> furniture = new TreeMap<>();
        for (ItemInfo item : snapshot.items()) {
            String name = ItemNames.normalize(ItemNames.basename(item.id()));
            String display = ItemNames.normalize(item.displayName());
            if (ItemNames.modded(item) && (FURNITURE.matcher(name).find() || FURNITURE.matcher(display).find())) {
                furniture.computeIfAbsent(item.modId(), key -> new ArrayList<>()).add(item);
            }
        }
        List<WoodMatrix.DecorMod> decorMods = furniture.entrySet().stream()
                .filter(entry -> entry.getValue().stream().map(ItemInfo::id).distinct().limit(2).count() == 2)
                .map(entry -> new WoodMatrix.DecorMod(entry.getKey(),
                        modNames.getOrDefault(entry.getKey(), entry.getKey())))
                .toList();

        Map<String, Map<String, Integer>> coverage = new LinkedHashMap<>();
        for (String woodId : woodSets.keySet()) {
            Map<String, Integer> row = new LinkedHashMap<>();
            for (WoodMatrix.DecorMod decorMod : decorMods) {
                row.put(decorMod.modId(), 0);
            }
            coverage.put(woodId, row);
        }

        Map<String, List<WoodMatrix.WoodSet>> woodByName = woodSets.values().stream()
                .collect(Collectors.groupingBy(wood -> ItemNames.path(wood.woodId())));
        List<String> woodNames = woodByName.keySet().stream()
                .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
                .toList();
        for (WoodMatrix.DecorMod decorMod : decorMods) {
            for (ItemInfo item : furniture.get(decorMod.modId())) {
                String name = ItemNames.normalize(ItemNames.basename(item.id()));
                WoodMatrix.WoodSet wood = findWood(name, decorMod.modId(), woodByName, woodNames);
                if (wood == null) {
                    wood = findWood(ItemNames.normalize(item.displayName()), decorMod.modId(), woodByName, woodNames);
                }
                if (wood != null) {
                    coverage.get(wood.woodId()).merge(decorMod.modId(), 1, Integer::sum);
                }
            }
        }

        coverage.replaceAll((key, row) -> Collections.unmodifiableMap(row));
        return new WoodMatrix(List.copyOf(woodSets.values()), decorMods, Collections.unmodifiableMap(coverage));
    }

    private static Map<String, WoodMatrix.WoodSet> findWoodSets(RegistrySnapshot snapshot, TagIndex index) {
        Map<String, WoodMatrix.WoodSet> woodSets = new TreeMap<>();
        for (ItemInfo item : snapshot.items()) {
            addWoodSet(woodSets, index, item.id(), item.modId());
        }
        for (String id : index.taggedItems()) {
            if (index.tags(id).contains("minecraft:planks")) {
                addWoodSet(woodSets, index, id, ItemNames.namespace(id));
            }
        }
        return woodSets;
    }

    private static void addWoodSet(Map<String, WoodMatrix.WoodSet> woodSets,
            TagIndex index, String plankId, String modId) {
        String name = ItemNames.normalize(ItemNames.basename(plankId));
        var match = PLANK_NAME.matcher(name);
        if (match.matches()) {
            name = match.group(1);
        } else if (index.tags(plankId).contains("minecraft:planks")) {
            var prefix = PLANK_PREFIX.matcher(name);
            if (prefix.matches()) {
                name = prefix.group(1);
            }
        } else {
            return;
        }
        if (!name.isEmpty()) {
            String id = ItemNames.namespace(plankId) + ":" + name;
            woodSets.putIfAbsent(id, new WoodMatrix.WoodSet(id, modId, title(name), plankId));
        }
    }

    private static WoodMatrix.WoodSet findWood(String name, String modId,
            Map<String, List<WoodMatrix.WoodSet>> woodByName, List<String> woodNames) {
        String padded = "_" + name + "_";
        for (String woodName : woodNames) {
            if (!padded.contains("_" + woodName + "_")) {
                continue;
            }
            List<WoodMatrix.WoodSet> matches = woodByName.get(woodName);
            if (matches.size() == 1) {
                return matches.get(0);
            }
            for (WoodMatrix.WoodSet wood : matches) {
                if (padded.contains("_" + wood.modId() + "_" + woodName + "_")) {
                    return wood;
                }
            }
            return matches.stream().filter(wood -> wood.modId().equals(modId)).findFirst()
                    .orElseGet(() -> matches.stream().filter(wood -> wood.modId().equals("minecraft"))
                            .findFirst().orElse(null));
        }
        return null;
    }

    private static String title(String name) {
        return Pattern.compile("_").splitAsStream(name)
                .map(word -> word.substring(0, 1).toUpperCase(Locale.ROOT) + word.substring(1))
                .collect(Collectors.joining(" "));
    }
}
