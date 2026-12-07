package dev.lasu.matchpatch.core.server;

import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.util.List;

@FunctionalInterface
public interface PackApplier {
    ApplyResult apply(String format, PatchPlan plan);

    default ApplyResult apply(String format, String target, PatchPlan plan) {
        return apply(format, plan);
    }

    default ApplyState state(RegistrySnapshot snapshot) {
        return new ApplyState(null, false, null, null, snapshot.kubejsInstalled(), List.of());
    }

    default RegistrySnapshot exportSnapshot(RegistrySnapshot snapshot) {
        return snapshot;
    }

    default void refreshSnapshot(RegistrySnapshot snapshot) {}

    default RegistrySnapshot refreshedSnapshot() {
        return null;
    }

    default ApplyResult undo() {
        throw new IllegalArgumentException("Undo is unavailable");
    }

    default ApplyResult reset() {
        throw new IllegalArgumentException("Clearing applied fixes is unavailable");
    }
}
