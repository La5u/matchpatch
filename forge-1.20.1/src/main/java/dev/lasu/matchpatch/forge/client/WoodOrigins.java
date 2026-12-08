package dev.lasu.matchpatch.forge.client;

import dev.lasu.matchpatch.core.analyze.WoodMatrix;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Tells furniture that a decor mod ships itself from furniture that Every Compat generated. The report only has the
 * combined count, so this matches the decor mod's own item names against the wood names.
 */
final class WoodOrigins {
    private final Map<String, Set<String>> nativeWoods = new HashMap<>();
    private final Map<String, ItemStack> icons = new HashMap<>();

    WoodOrigins(WoodMatrix matrix) {
        Map<String, List<WoodMatrix.WoodSet>> byName = matrix.woodSets().stream()
                .collect(Collectors.groupingBy(wood -> path(wood.woodId())));
        // Check dark_oak before oak.
        List<String> names = byName.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
        matrix.decorMods().forEach(mod -> nativeWoods.put(mod.modId(), new HashSet<>()));
        for (var entry : BuiltInRegistries.ITEM.entrySet()) {
            ResourceLocation id = entry.getKey().location();
            Set<String> found = nativeWoods.get(id.getNamespace());
            if (found == null || "everycomp".equals(id.getNamespace()) || !(entry.getValue() instanceof BlockItem)) {
                continue;
            }
            String name = "_" + id.getPath().substring(id.getPath().lastIndexOf('/') + 1) + "_";
            for (String wood : names) {
                if (name.contains("_" + wood + "_")) {
                    String match = resolve(byName.get(wood), name, wood, id.getNamespace());
                    if (match != null) {
                        found.add(match);
                        icons.computeIfAbsent(id.getNamespace(), key -> entry.getValue().getDefaultInstance());
                    }
                    break;
                }
            }
        }
    }

    private static String resolve(List<WoodMatrix.WoodSet> woods, String name, String wood, String decorMod) {
        if (woods.size() == 1) {
            return woods.get(0).woodId();
        }
        for (var candidate : woods) {
            if (name.contains("_" + candidate.modId() + "_" + wood + "_")) {
                return candidate.woodId();
            }
        }
        for (String mod : List.of(decorMod, "minecraft")) {
            for (var candidate : woods) {
                if (candidate.modId().equals(mod)) return candidate.woodId();
            }
        }
        return null;
    }

    boolean isNative(String woodId, String decorMod) {
        return nativeWoods.getOrDefault(decorMod, Set.of()).contains(woodId);
    }

    ItemStack icon(String decorMod) {
        return icons.getOrDefault(decorMod, ItemStack.EMPTY);
    }

    /** Every Compat module ids that name a decor mod differently, matching WoodMatrixDetector's credit. */
    private static final Map<String, String> EVERY_COMP_MODULES = Map.ofEntries(
            Map.entry("af", "another_furniture"), Map.entry("db", "decorative_blocks"), Map.entry("q", "quark"),
            Map.entry("fd", "farmersdelight"), Map.entry("hc", "handcrafted"), Map.entry("mcd", "mcwdoors"),
            Map.entry("mcw", "mcwwindows"), Map.entry("mcb", "mcwbridges"), Map.entry("mcfur", "mcwfurnitures"),
            Map.entry("mcr", "mcwroofs"), Map.entry("mct", "mcwtrpdoors"), Map.entry("mcfn", "mcwfences"),
            Map.entry("mcs", "mcwstairs"), Map.entry("sd", "storagedrawers"), Map.entry("sup", "supplementaries"),
            Map.entry("ap", "architects_palette"), Map.entry("tw", "twigs"), Map.entry("c", "create"));

    /** The decor mod that an Every Compat entry or module belongs to, e.g. mcfur -> mcwfurnitures. */
    static String decorMod(String module) {
        return EVERY_COMP_MODULES.getOrDefault(module, module);
    }

    static String path(String id) {
        return id.substring(id.indexOf(':') + 1);
    }
}
