package dev.lasu.matchpatch.core.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Keeps the exact pre-edit bytes of companion-mod configs (Every Compat, Almost Unified) so an edit can be undone.
 * Files are stored under {@code stateDir/companion-undo} at their config-relative path; a sibling
 * {@code <name>.absent} marker records that the file did not exist before the edit.
 */
public final class CompanionConfigBackup {
    public static final String DIR = "companion-undo";
    private static final String ABSENT = ".absent";

    private CompanionConfigBackup() {}

    private static List<String> files(boolean modern121) {
        return List.of(EveryCompatConfig.FILE_NAME,
                modern121 ? AlmostUnifiedConfig.MATERIALS_FILE : AlmostUnifiedConfig.UNIFY_FILE);
    }

    /** Saves the current bytes of each companion config (replacing any older snapshot). */
    public static void snapshotBeforeEdit(Path stateDir, Path configDir, boolean modern121) throws IOException {
        Path backup = stateDir.resolve(DIR);
        deleteTree(backup);
        for (String name : files(modern121)) {
            Path source = configDir.resolve(name);
            Path target = backup.resolve(name);
            Files.createDirectories(target.getParent());
            if (Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                Files.write(target, Files.readAllBytes(source));
            } else {
                Files.createFile(target.resolveSibling(target.getFileName() + ABSENT));
            }
        }
    }

    /** Restores the snapshot byte-for-byte, deletes it, and reports whether anything was restored. */
    public static boolean restoreIfPresent(Path stateDir, Path configDir, boolean modern121) throws IOException {
        Path backup = stateDir.resolve(DIR);
        if (!Files.isDirectory(backup, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        boolean restored = false;
        for (String name : files(modern121)) {
            Path saved = backup.resolve(name);
            Path target = configDir.resolve(name);
            if (Files.isRegularFile(saved, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(target.getParent());
                Path temporary = target.resolveSibling(target.getFileName() + ".matchpatch-restore");
                Files.write(temporary, Files.readAllBytes(saved));
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                restored = true;
            } else if (Files.exists(saved.resolveSibling(saved.getFileName() + ABSENT), LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(target);
                restored = true;
            }
        }
        deleteTree(backup);
        return restored;
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
