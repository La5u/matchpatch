package dev.lasu.matchpatch.neoforge.mixin;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Mixin(MappedRegistry.class)
abstract class ItemTagReloadMixin<T> {
    @Shadow private volatile Map<TagKey<T>, HolderSet.Named<T>> tags;
    @Shadow @Final private Object tagAdditionLock;
    @Shadow public abstract ResourceKey<? extends Registry<T>> key();

    @Unique private Set<TagKey<T>> matchpatch$loadedTags = Set.of();

    // Run after the incoming holders are validated and before vanilla copies the old tag map.
    @Inject(method = "bindTags", at = @At(value = "FIELD",
            target = "Lnet/minecraft/core/MappedRegistry;tags:Ljava/util/Map;", ordinal = 0))
    private void matchpatch$unbindDeletedTags(Map<TagKey<T>, List<Holder<T>>> loadedTags, CallbackInfo callback) {
        if (!key().equals(Registries.ITEM) || loadedTags.keySet().containsAll(matchpatch$loadedTags)) {
            return;
        }

        synchronized (tagAdditionLock) {
            var current = new IdentityHashMap<>(tags);
            current.entrySet().removeIf(entry -> {
                TagKey<T> tag = entry.getKey();
                if (!matchpatch$loadedTags.contains(tag) || loadedTags.containsKey(tag)) {
                    return false;
                }
                // Invalidate consumers holding the old set, including cached tag ingredients.
                ((NamedHolderSetInvoker) entry.getValue()).matchpatch$bind(List.of());
                return true;
            });
            tags = current;
        }
    }

    @Inject(method = "bindTags", at = @At("RETURN"))
    private void matchpatch$rememberLoadedTags(Map<TagKey<T>, List<Holder<T>>> loadedTags, CallbackInfo callback) {
        if (key().equals(Registries.ITEM)) {
            // Recipe decoding can create empty placeholders. Track only actual tag definitions.
            matchpatch$loadedTags = Set.copyOf(loadedTags.keySet());
        }
    }
}
