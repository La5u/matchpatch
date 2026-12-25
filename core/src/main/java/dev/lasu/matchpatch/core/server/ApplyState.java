package dev.lasu.matchpatch.core.server;

import com.google.gson.Gson;
import dev.lasu.matchpatch.core.export.PatchPlan;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

public record ApplyState(PatchPlan plan, boolean canUndo, String activeTarget, String format,
                         boolean kubejsInstalled, List<Target> availableTargets) {
    private static final Gson JSON = new Gson();

    /** Identifies the active patch, so a request based on an older one can be refused. Equal on server and client. */
    public String revision() {
        String state = JSON.toJson(Arrays.asList(JSON.toJsonTree(plan), canUndo, activeTarget, format));
        return UUID.nameUUIDFromBytes(state.getBytes(StandardCharsets.UTF_8)).toString();
    }

    public record Target(String id, String label, String path) {}
}
