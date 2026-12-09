package dev.lasu.matchpatch.forge.client;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;

/** Resolves item IDs to default stacks for the lifetime of the screen. */
final class ItemLookup {
    private final Map<String, ItemStack> stacks = new HashMap<>();

    /** Returns an empty stack for unknown items. */
    ItemStack stack(String id) {
        return stacks.computeIfAbsent(id, key -> {
            ResourceLocation location = ResourceLocation.tryParse(key);
            return location == null ? ItemStack.EMPTY : BuiltInRegistries.ITEM.getOptional(location)
                    .map(item -> item.getDefaultInstance()).orElse(ItemStack.EMPTY);
        });
    }
}
