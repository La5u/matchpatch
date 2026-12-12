package dev.lasu.matchpatch.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CompanionConfigBackupTest {
    @TempDir Path root;

    private final EveryCompatEdits wood = new EveryCompatEdits(Map.of("test", Map.of("pine", false)), null);
    private final AlmostUnifiedEdits priorities = new AlmostUnifiedEdits(List.of("test"), null);

    @Test
    void restoresExactBytesAndDeletesOnlyFilesCreatedByThisEdit() throws Exception {
        Path state = root.resolve("state");
        Path config = root.resolve("config");
        Path everycomp = config.resolve(EveryCompatConfig.FILE_NAME);
        Path materials = config.resolve(AlmostUnifiedConfig.MATERIALS_FILE);
        byte[] original = "# comment\r\n[entries]\n  oak = true \t\n# é".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.createDirectories(config);
        Files.write(everycomp, original);
        assertFalse(CompanionConfigBackup.restoreIfPresent(state, config, true));

        CompanionConfigBackup.apply(state, config, true, wood, priorities);
        assertTrue(Files.readString(everycomp).contains("pine"));
        assertTrue(Files.readString(materials).contains("test"));

        assertTrue(CompanionConfigBackup.restoreIfPresent(state, config, true));
        assertArrayEquals(original, Files.readAllBytes(everycomp));
        assertFalse(Files.exists(materials));
        assertFalse(CompanionConfigBackup.available(state));
        assertFalse(CompanionConfigBackup.restoreIfPresent(state, config, true));
    }

    @Test
    void undoIgnoresUnrelatedFilesCreatedOrEditedLaterOnBothVersions() throws Exception {
        for (boolean modern : List.of(false, true)) {
            Path state = root.resolve("state");
            Path config = root.resolve("config-" + modern);
            Path unified = config.resolve(modern ? AlmostUnifiedConfig.MATERIALS_FILE : AlmostUnifiedConfig.UNIFY_FILE);
            Path everycomp = config.resolve(EveryCompatConfig.FILE_NAME);
            CompanionConfigBackup.apply(state, config, modern, wood, AlmostUnifiedEdits.empty());
            Files.createDirectories(unified.getParent());
            Files.writeString(unified, "{}");
            assertTrue(CompanionConfigBackup.restoreIfPresent(state, config, modern));
            assertEquals("{}", Files.readString(unified));
            assertFalse(Files.exists(everycomp));

            Files.writeString(everycomp, "before");
            CompanionConfigBackup.apply(state, config, modern, EveryCompatEdits.empty(), priorities);
            assertTrue(Files.readString(unified).contains("test"));
            Files.writeString(everycomp, "external");
            assertTrue(CompanionConfigBackup.restoreIfPresent(state, config, modern));
            assertEquals("external", Files.readString(everycomp));
            assertEquals("{}", Files.readString(unified));
        }
    }

    @Test
    void conflictInSecondFileBlocksBothRestoresAndUndoCanBeRetried() throws Exception {
        Path state = root.resolve("state");
        Path config = root.resolve("config");
        Path unified = config.resolve(AlmostUnifiedConfig.UNIFY_FILE);
        Path everycomp = config.resolve(EveryCompatConfig.FILE_NAME);
        CompanionConfigBackup.apply(state, config, false, wood, priorities);
        String expected = Files.readString(unified);
        Files.writeString(unified, "external");
        assertThrows(IOException.class, () -> CompanionConfigBackup.restoreIfPresent(state, config, false));
        assertTrue(Files.exists(everycomp));
        assertEquals("external", Files.readString(unified));
        assertTrue(CompanionConfigBackup.available(state));
        Files.writeString(unified, expected);
        Files.delete(everycomp); // Simulate an interrupted restore.
        assertTrue(CompanionConfigBackup.restoreIfPresent(state, config, false));
        assertFalse(Files.exists(unified));
    }

    @Test
    void invalidSecondFileAndNoOpKeepPreviousUndoAndFirstFile() throws Exception {
        Path state = root.resolve("state");
        Path config = root.resolve("config");
        Path unified = config.resolve(AlmostUnifiedConfig.UNIFY_FILE);
        Path everycomp = config.resolve(EveryCompatConfig.FILE_NAME);
        CompanionConfigBackup.apply(state, config, false, wood, null);
        String before = Files.readString(everycomp);
        CompanionConfigBackup.apply(state, config, false, wood, null);
        Files.createDirectories(unified.getParent());
        Files.writeString(unified, "[]");
        var changed = new EveryCompatEdits(Map.of("test", Map.of("fir", false)), null);
        assertThrows(IOException.class, () -> CompanionConfigBackup.apply(state, config, false, changed, priorities));
        assertEquals(before, Files.readString(everycomp));
        assertTrue(CompanionConfigBackup.restoreIfPresent(state, config, false));
        assertFalse(Files.exists(everycomp));
        assertEquals("[]", Files.readString(unified));
    }

    @Test
    void failureWritingSecondConfigRollsBackFirstAndPreservesEarlierUndo() throws Exception {
        assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"));
        Path state = root.resolve("state");
        Path config = root.resolve("config");
        Path unified = config.resolve(AlmostUnifiedConfig.UNIFY_FILE);
        Files.createDirectories(unified.getParent());
        Files.writeString(unified, "{}");
        CompanionConfigBackup.apply(state, config, false, wood, null);
        Path everycomp = config.resolve(EveryCompatConfig.FILE_NAME);
        String before = Files.readString(everycomp);
        var originalPermissions = Files.getPosixFilePermissions(unified.getParent());
        try {
            Files.setPosixFilePermissions(unified.getParent(), PosixFilePermissions.fromString("r-x------"));
            assumeTrue(!Files.isWritable(unified.getParent()));
            var changed = new EveryCompatEdits(Map.of("test", Map.of("fir", false)), null);
            assertThrows(IOException.class, () -> CompanionConfigBackup.apply(state, config, false, changed, priorities));
            assertEquals(before, Files.readString(everycomp));
            assertEquals("{}", Files.readString(unified));
        } finally {
            Files.setPosixFilePermissions(unified.getParent(), originalPermissions);
        }
        assertTrue(CompanionConfigBackup.restoreIfPresent(state, config, false));
        assertFalse(Files.exists(everycomp));
    }

    @Test
    void oldUnscopedSnapshotsAreLeftIntactForManualRecovery() throws Exception {
        Path state = root.resolve("state");
        Path old = Files.createDirectories(state.resolve("companion-undo")).resolve("everycomp-entries.toml.absent");
        Files.createFile(old);
        Path config = Files.createDirectories(root.resolve("config"));
        Path everycomp = Files.writeString(config.resolve(EveryCompatConfig.FILE_NAME), "external");
        assertFalse(CompanionConfigBackup.restoreIfPresent(state, config, false));
        assertEquals("external", Files.readString(everycomp));
        assertTrue(Files.exists(old));
    }
}
