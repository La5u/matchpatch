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

    static String path(String id) {
        return id.substring(id.indexOf(':') + 1);
    }
}
