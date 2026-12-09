package dev.lasu.matchpatch.fabric.mixin;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

@Mixin(HolderSet.Named.class)
public interface NamedHolderSetInvoker<T> {
    @Invoker("bind")
    void matchpatch$bind(List<Holder<T>> contents);
}
