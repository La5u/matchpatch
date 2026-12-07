package dev.lasu.matchpatch.core.server;

import dev.lasu.matchpatch.core.export.PatchPlan;

import java.util.List;

public record ApplyState(PatchPlan plan, boolean canUndo, String activeTarget, String format,
                         boolean kubejsInstalled, List<Target> availableTargets) {
    public record Target(String id, String label, String path) {}
}
