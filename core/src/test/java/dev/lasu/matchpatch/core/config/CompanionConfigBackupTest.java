package dev.lasu.matchpatch.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CompanionConfigBackupTest {
    @TempDir Path root;

    @Test
    void restoresExactBytesAndDeletesFilesThatDidNotExist() throws Exception {
        Path state = root.resolve("state");
        Path config = root.resolve("config");
        Path everycomp = config.resolve(EveryCompatConfig.FILE_NAME);
        Path materials = config.resolve(AlmostUnifiedConfig.MATERIALS_FILE);
        byte[] original = "# comment\r\n[entries]\n  oak = true \t\né".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.createDirectories(config);
        Files.write(everycomp, original);
        assertFalse(CompanionConfigBackup.restoreIfPresent(state, config, true));

        CompanionConfigBackup.snapshotBeforeEdit(state, config, true);
        Files.writeString(everycomp, "[entries]\noak = false\n");
        Files.createDirectories(materials.getParent());
        Files.writeString(materials, "{}");

        assertTrue(CompanionConfigBackup.restoreIfPresent(state, config, true));
        assertArrayEquals(original, Files.readAllBytes(everycomp));
        assertFalse(Files.exists(materials));
        assertFalse(Files.exists(state.resolve(CompanionConfigBackup.DIR)));
        assertFalse(CompanionConfigBackup.restoreIfPresent(state, config, true));
    }

    @Test
    void legacyModeBacksUpUnifyJson() throws Exception {
        Path state = root.resolve("state");
        Path config = root.resolve("config");
        Path unify = config.resolve(AlmostUnifiedConfig.UNIFY_FILE);
        Files.createDirectories(unify.getParent());
        Files.writeString(unify, "{\"modPriorities\":[\"minecraft\"]}");
        CompanionConfigBackup.snapshotBeforeEdit(state, config, false);
        Files.writeString(unify, "{}");
        Files.createFile(config.resolve(EveryCompatConfig.FILE_NAME));

        assertTrue(CompanionConfigBackup.restoreIfPresent(state, config, false));
        assertEquals("{\"modPriorities\":[\"minecraft\"]}", Files.readString(unify));
        assertFalse(Files.exists(config.resolve(EveryCompatConfig.FILE_NAME)));
    }
}
