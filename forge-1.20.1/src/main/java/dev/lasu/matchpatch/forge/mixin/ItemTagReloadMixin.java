package dev.lasu.matchpatch.forge.mixin;

import com.google.common.collect.Multimap;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

@Mixin(targets = "net.minecraftforge.registries.NamespacedWrapper", remap = false)
abstract class ItemTagReloadMixin<T> {
    @Shadow private volatile Map<TagKey<T>, HolderSet.Named<T>> tags;
    @Shadow @Final private Multimap<TagKey<T>, Supplier<T>> optionalTags;

    // NamespacedWrapper is a Forge class, so use both the development and SRG names.
    @Inject(method = {"bindTags", "m_203652_"}, at = @At("HEAD"), remap = false)
    private void matchpatch$unbindRemovedItemTags(Map<TagKey<T>, List<Holder<T>>> loadedTags, CallbackInfo callback) {
        if (!((Registry<?>) (Object) this).key().equals(Registries.ITEM)) {
            return;
        }

        // Forge carries the old tag map into the new binding. A deleted tag must lose its
        // members both in that map and in any holder set a caller retained across the reload.
        var current = new IdentityHashMap<>(tags);
        current.entrySet().removeIf(entry -> {
            TagKey<T> key = entry.getKey();
            if (loadedTags.containsKey(key) || optionalTags.containsKey(key)) {
                return false;
            }
            entry.getValue().bind(List.of());
            return true;
        });
        tags = current;
    }
}
