package dev.lasu.matchpatch.core.server;

import java.util.List;

public record ApplyResult(boolean ok, List<String> writtenFiles, boolean reloaded) {

    public ApplyResult {
        writtenFiles = List.copyOf(writtenFiles);
    }
}
