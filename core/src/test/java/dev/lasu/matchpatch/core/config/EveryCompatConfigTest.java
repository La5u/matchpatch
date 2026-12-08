package dev.lasu.matchpatch.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EveryCompatConfigTest {
    private static final String SAMPLE = """
            # Top comment
            unknown = "keep # this"

            #Disables whole block types.
            [types]

            \t[types.wood_type.biomesoplenty]
            \t\tfir = true   # tall tree
            \t\tmahogany=false

            \t[types.leaves_type.biomesoplenty]
            \t\tfir = true

            [entries.wood_type.another_furniture]
            \tchair = true
            [entries.legacy_decor]
            table = true
            [other]
            list = [
              "[types.wood_type.fake]",
              "a", # comment ]
            ]
            text = \"""
            [types.wood_type.fake]
            fir = true
            \"""
            """;
    @TempDir Path config;

    @Test
    void readsTogglesFromBothEntryLayoutsAndIgnoresEverythingElse() throws Exception {
        write(SAMPLE);
        var state = EveryCompatConfig.read(config, true);
        assertTrue(state.installed());
        assertTrue(state.fileExists());
        assertEquals(Map.of("biomesoplenty", Map.of("fir", true, "mahogany", false)), state.woodTypes());
        assertEquals(Map.of("another_furniture", Map.of("chair", true), "legacy_decor", Map.of("table", true)),
                state.entries());
    }

    @Test
    void changesOnlyTheRequestedValues() throws Exception {
        write(SAMPLE);
        apply(Map.of("biomesoplenty", Map.of("fir", false, "mahogany", true)),
                Map.of("another_furniture", Map.of("chair", false), "legacy_decor", Map.of("table", false)));
        assertEquals(SAMPLE.replace("fir = true   # tall tree", "fir = false   # tall tree")
                .replace("mahogany=false", "mahogany=true").replace("chair = true", "chair = false")
                .replace("table = true", "table = false"), text());
    }

    @Test
    void insertsIntoExistingSectionsAndAppendsMissingOnes() throws Exception {
        write(SAMPLE);
        apply(Map.of("biomesoplenty", Map.of("palm", false), "newmod", Map.of("pine", false)),
                Map.of("legacy_decor", Map.of("lamp", false), "fresh", Map.of("bench", false)));
        assertEquals(SAMPLE.replace("\t\tmahogany=false\n", "\t\tmahogany=false\n\t\tpalm = false\n")
                .replace("table = true\n", "table = true\nlamp = false\n")
                + "\n[types.wood_type.newmod]\npine = false\n\n[entries.wood_type.fresh]\nbench = false\n", text());
        var state = EveryCompatConfig.read(config, true);
        assertEquals(false, state.woodTypes().get("biomesoplenty").get("palm"));
        assertEquals(false, state.entries().get("fresh").get("bench"));
    }

    @Test
    void insertsAfterMultilineValuesAndIntoEmptySections() throws Exception {
        write("[types.wood_type.a]\nlist = [\n  1,\n]\n\n[types.wood_type.b]\n# empty\n");
        apply(Map.of("a", Map.of("fir", false), "b", Map.of("fir", true)), Map.of());
        assertEquals("[types.wood_type.a]\nlist = [\n  1,\n]\nfir = false\n\n[types.wood_type.b]\nfir = true\n# empty\n",
                text());
    }

    @Test
    void keepsWindowsLineEndingsAndAMissingFinalNewline() throws Exception {
        write("[types.wood_type.a]\r\nfir = true\r\npine = true");
        apply(Map.of("a", Map.of("pine", false)), Map.of());
        assertEquals("[types.wood_type.a]\r\nfir = true\r\npine = false", text());
        apply(Map.of("a", Map.of("oak", false)), Map.of());
        assertEquals("[types.wood_type.a]\r\nfir = true\r\npine = false\r\noak = false\r\n", text());
    }

    @Test
    void supportsDottedAndQuotedKeysWithoutRedefiningTheTable() throws Exception {
        write("[types.\"wood_type\"]\nmod.fir = true\nmod.'big/pine' = true\n");
        assertEquals(Map.of("mod", Map.of("fir", true, "big/pine", true)),
                EveryCompatConfig.read(config, true).woodTypes());
        apply(Map.of("mod", Map.of("big/pine", false, "small/pine", false)), Map.of());
        assertEquals("[types.\"wood_type\"]\nmod.fir = true\nmod.'big/pine' = false\nmod.\"small/pine\" = false\n", text());
    }

    @Test
    void escapesKeysSoTheyCannotInjectLines() throws Exception {
        String name = "x\" = true\n[evil]\\";
        apply(Map.of("mod.with.dots", Map.of(name, false)), Map.of());
        assertEquals(2, text().lines().count());
        assertEquals(Map.of("mod.with.dots", Map.of(name, false)), EveryCompatConfig.read(config, true).woodTypes());
    }

    @Test
    void createsTheFileOnlyWhenThereAreEdits() throws Exception {
        var state = EveryCompatConfig.read(config, false);
        assertFalse(state.installed());
        assertFalse(state.fileExists());
        EveryCompatConfig.applyEdits(config, EveryCompatEdits.empty());
        assertFalse(Files.exists(file()));
        apply(Map.of("mod", Map.of("fir", false)), Map.of());
        assertEquals("[types.wood_type.mod]\nfir = false\n", text());
        try (var files = Files.list(config)) {
            assertEquals(List.of(file()), files.toList());
        }
    }

    @Test
    void doesNotRewriteTheFileWhenNothingChanges() throws Exception {
        write(SAMPLE);
        var time = FileTime.fromMillis(1_000_000);
        Files.setLastModifiedTime(file(), time);
        apply(Map.of("biomesoplenty", Map.of("fir", true)), Map.of());
        assertEquals(time, Files.getLastModifiedTime(file()));
    }

    @Test
    void refusesToEditBrokenToml() throws Exception {
        for (String broken : List.of("[types\nfir = true\n", "text = \"\"\"\nnever closed\n", "just words\n")) {
            write(broken);
            assertThrows(IOException.class, () -> apply(Map.of("mod", Map.of("fir", false)), Map.of()));
            assertEquals(broken, text());
        }
    }

    @Test
    void editsWithoutTogglesAreEmpty() {
        assertTrue(new EveryCompatEdits(null, Map.of("mod", Map.of())).isEmpty());
        assertFalse(new EveryCompatEdits(null, Map.of("mod", Map.of("chair", true))).isEmpty());
    }

    private void apply(Map<String, Map<String, Boolean>> types, Map<String, Map<String, Boolean>> entries)
            throws IOException {
        EveryCompatConfig.applyEdits(config, new EveryCompatEdits(types, entries));
    }

    private Path file() {
        return config.resolve(EveryCompatConfig.FILE_NAME);
    }

    private void write(String text) throws IOException {
        Files.writeString(file(), text);
    }

    private String text() throws IOException {
        return Files.readString(file());
    }
}
