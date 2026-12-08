package dev.lasu.matchpatch.core.server;

import java.util.List;

/** {@code message} is an optional human-readable note (e.g. a no-op apply); null when there is nothing to add. */
public record ApplyResult(boolean ok, List<String> writtenFiles, boolean reloaded,
                          ApplyVerification verification, List<String> warnings, String message) {
    public static final String NO_CHANGES = "No changes to apply (undo history preserved)";

    public ApplyResult {
        writtenFiles = List.copyOf(writtenFiles);
        warnings = List.copyOf(warnings);
    }

    public ApplyResult(boolean ok, List<String> writtenFiles, boolean reloaded,
                       ApplyVerification verification, List<String> warnings) {
        this(ok, writtenFiles, reloaded, verification, warnings, null);
    }

    public ApplyResult(boolean ok, List<String> writtenFiles, boolean reloaded) {
        this(ok, writtenFiles, reloaded, null, List.of());
    }

    /** True when the apply found nothing to change and left files, reload and undo history alone. */
    public boolean unchanged() {
        return NO_CHANGES.equals(message);
    }
}
