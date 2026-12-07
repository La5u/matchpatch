package dev.lasu.matchpatch.core.server;

import java.util.List;

public record ApplyResult(boolean ok, List<String> writtenFiles, boolean reloaded,
                          ApplyVerification verification, List<String> warnings) {
    public ApplyResult {
        writtenFiles = List.copyOf(writtenFiles);
        warnings = List.copyOf(warnings);
    }

    public ApplyResult(boolean ok, List<String> writtenFiles, boolean reloaded) {
        this(ok, writtenFiles, reloaded, null, List.of());
    }
}
