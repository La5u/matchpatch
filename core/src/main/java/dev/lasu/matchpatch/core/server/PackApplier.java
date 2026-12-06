package dev.lasu.matchpatch.core.server;

import dev.lasu.matchpatch.core.export.PatchPlan;

@FunctionalInterface
public interface PackApplier {
    ApplyResult apply(String format, PatchPlan plan);
}
