package dev.lasu.matchpatch.fabric.mixin;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

@Mixin(MappedRegistry.class)
abstract class ItemTagReloadMixin<T> {
    @Shadow private volatile Map<TagKey<T>, HolderSet.Named<T>> tags;

    @Inject(method = "bindTags", at = @At("HEAD"))
    private void matchpatch$unbindRemovedItemTags(Map<TagKey<T>, List<Holder<T>>> loadedTags, CallbackInfo callback) {
        if (!((Registry<?>) (Object) this).key().equals(Registries.ITEM)) {
            return;
        }

        // Vanilla keeps the previous named sets. Clear removed tags so undo also updates cached ingredients.
        var current = new IdentityHashMap<>(tags);
        current.entrySet().removeIf(entry -> {
            if (loadedTags.containsKey(entry.getKey())) {
                return false;
            }
            @SuppressWarnings("unchecked")
            var holderSet = (NamedHolderSetInvoker<T>) (Object) entry.getValue();
            holderSet.matchpatch$bind(List.of());
            return true;
        });
        tags = current;
    }
}
