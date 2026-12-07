package dev.lasu.matchpatch.neoforge.mixin;

import net.minecraft.core.HolderSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

@Mixin(HolderSet.Named.class)
public interface NamedHolderSetInvoker {
    @Invoker("bind")
    void matchpatch$bind(List<?> holders);
}
