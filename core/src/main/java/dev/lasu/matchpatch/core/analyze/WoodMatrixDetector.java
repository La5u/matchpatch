package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class WoodMatrixDetector {
    private static final Pattern PLANK_PREFIX = Pattern.compile("^planks?_(.+)$");
    private static final Pattern BOARD_NAME = Pattern.compile("^(.+)_boards?$");
    private static final Pattern WOOD_COMPANION =
            Pattern.compile("^(.+)_(?:saplings?|fences?|doors?|trapdoors?|bookshel(?:f|ves))$");
    private static final Pattern VARIANT_PREFIX = Pattern.compile("^(?:vertical|mossy|reinforced)_(.+)$");
    private static final Pattern FURNITURE = ItemNames.tokens(
            "chairs?|tables?|shel(?:f|ves)|bookshel(?:f|ves)|cabinets?|pillars?|bench(?:es)?|"
                    + "fences?|doors?|trapdoors?|bridges?|beds?|stools?|columns?|beams?|palisades?|"
                    + "desks?|counters?|drawers?|wardrobes?|shutters?|windows?|walls?");
    private static final Pattern FENCE = ItemNames.tokens("fences?|walls?|palisades?");
    private static final Map<String, List<String>> EVERY_COMP_MODULES = Map.ofEntries(
            Map.entry("af", List.of("another_furniture")),
            Map.entry("db", List.of("decorative_blocks")),
            Map.entry("q", List.of("quark")),
            Map.entry("fd", List.of("farmersdelight")),
            Map.entry("hc", List.of("handcrafted")),
            Map.entry("mcd", List.of("mcwdoors")),
            Map.entry("mcw", List.of("mcwwindows")),
            Map.entry("mcb", List.of("mcwbridges")),
            Map.entry("mcfur", List.of("mcwfurnitures")),
            Map.entry("mcwfurnitures", List.of("mcwfurnitures")),
            Map.entry("mcr", List.of("mcwroofs")),
            Map.entry("mcwroofs", List.of("mcwroofs")),
            Map.entry("mct", List.of("mcwtrpdoors")),
            Map.entry("mcwtrpdoors", List.of("mcwtrpdoors")),
            Map.entry("mcfn", List.of("mcwfences")),
            Map.entry("mcwfences", List.of("mcwfences")),
            Map.entry("mcs", List.of("mcwstairs")),
            Map.entry("mcwstairs", List.of("mcwstairs")),
            Map.entry("mcwdoors", List.of("mcwdoors")),
            Map.entry("mcwwindows", List.of("mcwwindows")),
            Map.entry("mcwbridges", List.of("mcwbridges")),
            Map.entry("another_furniture", List.of("another_furniture")),
            Map.entry("farmersdelight", List.of("farmersdelight")),
            Map.entry("sd", List.of("storagedrawers")),
            Map.entry("sup", List.of("supplementaries")),
            Map.entry("ap", List.of("architects_palette")),
            Map.entry("tw", List.of("twigs")),
            Map.entry("c", List.of("create")),
            Map.entry("cf", List.of("cfm", "refurbished_furniture")),
            Map.entry("cfm", List.of("cfm")),
            Map.entry("rfm", List.of("refurbished_furniture")));

    public static WoodMatrix detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static WoodMatrix detect(RegistrySnapshot snapshot, TagIndex index) {
        Map<String, WoodMatrix.WoodSet> woodSets = findWoodSets(snapshot, index);
        Map<String, String> modNames = new HashMap<>();
        for (ModInfo mod : snapshot.mods()) {
            modNames.put(mod.modId(), mod.name());
        }

        Map<String, List<WoodMatrix.WoodSet>> woodByName = woodSets.values().stream()
                .collect(Collectors.groupingBy(wood -> ItemNames.path(wood.woodId())));
        List<String> woodNames = woodByName.keySet().stream()
                .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
                .toList();
        Map<String, Map<String, String>> furniture = new TreeMap<>();
        for (ItemInfo item : snapshot.items()) {
            if (!item.isBlockItem() || !ItemNames.modded(item)) {
                continue;
            }
            String name = ItemNames.normalize(ItemNames.basename(item.id()));
            String display = ItemNames.normalize(item.displayName());
            if (!FURNITURE.matcher(name).find() && !FURNITURE.matcher(display).find()) {
                continue;
            }
            String decorMod = item.modId();
            WoodMatrix.WoodSet wood = null;
            if ("everycomp".equals(ItemNames.namespace(item.id()))) {
                decorMod = "everycomp";
                String[] parts = ItemNames.path(item.id()).split("/", -1);
                if (parts.length == 3 && !parts[0].isEmpty() && !parts[1].isEmpty() && !parts[2].isEmpty()) {
                    decorMod = everyCompatDecorMod(parts[0], name, modNames.keySet());
                    wood = findWoodInNamespace(name, parts[1], woodSets, woodNames);
                    if (wood == null) {
                        wood = findWoodInNamespace(display, parts[1], woodSets, woodNames);
                    }
                }
            }
            if (wood == null) {
                wood = findWood(name, decorMod, woodByName, woodNames);
            }
            if (wood == null) {
                wood = findWood(display, decorMod, woodByName, woodNames);
            }
            if (wood != null) {
                furniture.computeIfAbsent(decorMod, key -> new LinkedHashMap<>())
                        .put(item.id(), wood.woodId());
            }
        }
        List<WoodMatrix.DecorMod> decorMods = furniture.entrySet().stream()
                .filter(entry -> entry.getValue().size() >= 2)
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

        for (WoodMatrix.DecorMod decorMod : decorMods) {
            furniture.get(decorMod.modId()).values().forEach(woodId ->
                    coverage.get(woodId).merge(decorMod.modId(), 1, Integer::sum));
        }

        coverage.replaceAll((key, row) -> Collections.unmodifiableMap(row));
        return new WoodMatrix(List.copyOf(woodSets.values()), decorMods, Collections.unmodifiableMap(coverage));
    }

    private static String everyCompatDecorMod(String module, String name, Set<String> loadedMods) {
        if (loadedMods.contains(module)) {
            return module;
        }
        List<String> candidates = EVERY_COMP_MODULES.getOrDefault(module, List.of("everycomp"));
        if ("mcf".equals(module)) {
            candidates = FENCE.matcher(name).find()
                    ? List.of("mcwfences", "mcwfurnitures")
                    : List.of("mcwfurnitures", "mcwfences");
        }
        return candidates.stream().filter(loadedMods::contains).findFirst().orElse(candidates.get(0));
    }

    private static WoodMatrix.WoodSet findWoodInNamespace(String name, String namespace,
            Map<String, WoodMatrix.WoodSet> woodSets, List<String> woodNames) {
        String padded = "_" + name + "_";
        for (String woodName : woodNames) {
            if (padded.contains("_" + woodName + "_")) {
                WoodMatrix.WoodSet wood = woodSets.get(namespace + ":" + woodName);
                if (wood != null) {
                    return wood;
                }
            }
        }
        return null;
    }

    private static Map<String, WoodMatrix.WoodSet> findWoodSets(RegistrySnapshot snapshot, TagIndex index) {
        Set<String> companions = new HashSet<>();
        snapshot.items().stream().filter(ItemInfo::isBlockItem).forEach(item -> {
            String name = ItemNames.normalize(ItemNames.basename(item.id()));
            String family = WoodMaterial.logFamily(name);
            if (family == null) {
                var match = WOOD_COMPANION.matcher(name);
                family = match.matches() ? match.group(1) : null;
            }
            if (family != null) {
                companions.add(ItemNames.namespace(item.id()) + ":" + family);
            }
        });
        Map<String, WoodMatrix.WoodSet> woodSets = new TreeMap<>();
        for (ItemInfo item : snapshot.items()) {
            if (item.isBlockItem()) {
                addWoodSet(woodSets, index, companions, item.id(), item.modId());
            }
        }
        for (String id : index.taggedItems()) {
            if (index.tags(id).contains("minecraft:planks")) {
                addWoodSet(woodSets, index, companions, id, ItemNames.namespace(id));
            }
        }
        Map<String, Set<String>> plankTagsByName = new HashMap<>();
        for (var wood : woodSets.values()) {
            plankTagsByName.computeIfAbsent(ItemNames.path(wood.woodId()), key -> new HashSet<>())
                    .addAll(index.tags(wood.plankId()));
        }
        woodSets.values().removeIf(wood -> isVariant(wood, index, plankTagsByName));
        return woodSets;
    }

    private static void addWoodSet(Map<String, WoodMatrix.WoodSet> woodSets,
            TagIndex index, Set<String> companions, String plankId, String modId) {
        String name = ItemNames.normalize(ItemNames.basename(plankId));
        boolean tagged = index.tags(plankId).contains("minecraft:planks");
        String family = WoodMaterial.plankFamily(name);
        if (family != null) {
            name = family;
        } else if (tagged) {
            var prefix = PLANK_PREFIX.matcher(name);
            if (prefix.matches()) {
                name = prefix.group(1);
            } else if (!BOARD_NAME.matcher(name).matches()) {
                return;
            }
        } else {
            return;
        }
        String namespace = ItemNames.namespace(plankId);
        String id = namespace + ":" + name;
        if (tagged || "minecraft".equals(namespace) || companions.contains(id)) {
            woodSets.putIfAbsent(id, new WoodMatrix.WoodSet(id, modId, title(name), plankId));
        }
    }

    private static boolean isVariant(WoodMatrix.WoodSet wood, TagIndex index, Map<String, Set<String>> plankTagsByName) {
        if ("minecraft".equals(wood.modId())) {
            return false;
        }
        String name = ItemNames.path(wood.woodId());
        var variant = VARIANT_PREFIX.matcher(name);
        if (name.endsWith("_painted") || (variant.matches() && plankTagsByName.containsKey(variant.group(1)))) {
            return true;
        }
        // A species-specific plank tag can tie a decorative finish to the original plank.
        for (String tag : index.tags(wood.plankId())) {
            String family = WoodMaterial.plankFamily(ItemNames.basename(tag));
            if (family != null && name.endsWith("_" + family)
                    && plankTagsByName.getOrDefault(family, Set.of()).contains(tag)) {
                return true;
            }
        }
        return false;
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
