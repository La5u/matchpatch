package dev.lasu.matchpatch.core.draft;

import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.export.PatchPlan;

public record DraftState(PatchPlan plan, EveryCompatEdits everyCompatEdits, AlmostUnifiedEdits almostUnifiedEdits,
                         String format, long savedAtEpochMs) {
    public DraftState {
        everyCompatEdits = everyCompatEdits == null ? EveryCompatEdits.empty() : everyCompatEdits;
        almostUnifiedEdits = almostUnifiedEdits == null ? AlmostUnifiedEdits.empty() : almostUnifiedEdits;
        format = format == null ? "datapack" : format;
        if (!format.equals("datapack") && !format.equals("kubejs")) {
            throw new IllegalArgumentException("Expected format datapack or kubejs");
        }
    }
}
