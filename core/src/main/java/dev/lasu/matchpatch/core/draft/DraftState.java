package dev.lasu.matchpatch.core.draft;

import com.google.gson.Gson;
import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.export.PatchPlan;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

public record DraftState(PatchPlan plan, EveryCompatEdits everyCompatEdits, AlmostUnifiedEdits almostUnifiedEdits,
                         String format, long savedAtEpochMs, String base) {
    private static final Gson JSON = new Gson();

    public DraftState {
        everyCompatEdits = everyCompatEdits == null ? EveryCompatEdits.empty() : everyCompatEdits;
        almostUnifiedEdits = almostUnifiedEdits == null ? AlmostUnifiedEdits.empty() : almostUnifiedEdits;
        format = format == null ? "datapack" : format;
        if (!format.equals("datapack") && !format.equals("kubejs")) {
            throw new IllegalArgumentException("Expected format datapack or kubejs");
        }
    }

    public DraftState(PatchPlan plan, EveryCompatEdits everyCompatEdits, AlmostUnifiedEdits almostUnifiedEdits,
                      String format, long savedAtEpochMs) {
        this(plan, everyCompatEdits, almostUnifiedEdits, format, savedAtEpochMs, null);
    }

    /** Identifies the patch, or no patch, that was active when a draft was saved. */
    public static String baseOf(PatchPlan active) {
        return UUID.nameUUIDFromBytes(JSON.toJson(active).getBytes(StandardCharsets.UTF_8)).toString();
    }
}
