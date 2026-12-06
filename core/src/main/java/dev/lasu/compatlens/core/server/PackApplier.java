package dev.lasu.compatlens.core.server;

import dev.lasu.compatlens.core.export.PatchPlan;

@FunctionalInterface
public interface PackApplier {
    ApplyResult apply(String format, PatchPlan plan);
}
