package dev.lasu.matchpatch.core.config;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import dev.lasu.matchpatch.core.export.DatapackExporter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** One instance-wide undo record. Legacy companion-undo/ snapshots lack ownership data and stay untouched. */
public final class CompanionConfigBackup {
    private static final String FILE = "companion-undo.json";
    private static final Gson JSON = new Gson();

    // The editors read UTF-8. A null original means this operation created the file.
    private record Change(String name, String before, String after) {}
    private record Snapshot(List<Change> changes) {}

    private CompanionConfigBackup() {}

    public static boolean available(Path stateDir) {
        return Files.isRegularFile(stateDir.resolve(FILE), LinkOption.NOFOLLOW_LINKS);
    }

    private static String unified(boolean modern121) {
        return modern121 ? AlmostUnifiedConfig.MATERIALS_FILE : AlmostUnifiedConfig.UNIFY_FILE;
    }

    /** Render both edits on copies first. A rejected or identical edit keeps the previous undo step. */
    public static synchronized void apply(Path stateDir, Path configDir, boolean modern121,
                                          EveryCompatEdits ec, AlmostUnifiedEdits au) throws IOException {
        var names = new ArrayList<String>();
        if (ec != null && !ec.isEmpty()) names.add(EveryCompatConfig.FILE_NAME);
        if (au != null && !au.isEmpty()) names.add(unified(modern121));
        if (names.isEmpty()) return;
        var changes = new ArrayList<Change>();
        Path stage = Files.createTempDirectory(Files.createDirectories(stateDir), "companion-");
        try {
            for (String name : names) {
                String before = read(configDir, name);
                if (before != null) write(stage, name, before);
                if (name.equals(EveryCompatConfig.FILE_NAME)) EveryCompatConfig.applyEdits(stage, ec);
                else AlmostUnifiedConfig.applyEdits(stage, au, modern121);
                String after = read(stage, name);
                if (!Objects.equals(before, after)) changes.add(new Change(name, before, after));
            }
        } finally {
            try (var paths = Files.walk(stage)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        if (!changes.isEmpty()) transact(stateDir, configDir, changes, false);
    }

    public static synchronized boolean restoreIfPresent(Path stateDir, Path configDir, boolean modern121)
            throws IOException {
        if (!available(stateDir)) return false;
        Snapshot snapshot;
        try {
            snapshot = JSON.fromJson(read(stateDir, FILE), Snapshot.class);
        } catch (JsonParseException e) {
            throw new IOException("Invalid companion undo record", e);
        }
        if (snapshot == null || snapshot.changes() == null || snapshot.changes().isEmpty()) {
            throw new IOException("Empty companion undo record");
        }
        var allowed = new HashSet<>(List.of(EveryCompatConfig.FILE_NAME, unified(modern121)));
        for (Change change : snapshot.changes()) {
            if (change == null || !allowed.remove(change.name()) || change.after() == null) {
                throw new IOException("Invalid or incompatible companion undo record");
            }
        }
        transact(stateDir, configDir, snapshot.changes(), true);
        return true;
    }

    private static void transact(Path state, Path config, List<Change> changes, boolean undo) throws IOException {
        var pending = new ArrayList<Change>();
        for (Change change : changes) {
            Change step = undo ? new Change(change.name(), change.after(), change.before()) : change;
            // Undo can resume after an interrupted write or restore.
            if (undo && Objects.equals(read(config, step.name()), step.after())) continue;
            requireUnchanged(config, step.name(), step.before());
            pending.add(step);
        }
        String previous = read(state, FILE);
        // Persist both sides before changing the first live file, so even an interrupted edit can be undone.
        if (!undo) write(state, FILE, JSON.toJson(new Snapshot(changes)));
        int done = 0;
        try {
            for (Change step : pending) {
                requireUnchanged(config, step.name(), step.before());
                write(config, step.name(), step.after());
                done++;
            }
            if (undo) Files.delete(state.resolve(FILE));
        } catch (IOException | RuntimeException failure) {
            try {
                while (done > 0) {
                    Change step = pending.get(--done);
                    requireUnchanged(config, step.name(), step.after());
                    write(config, step.name(), step.before());
                }
                if (!undo) write(state, FILE, previous);
            } catch (IOException | RuntimeException rollback) {
                failure.addSuppressed(rollback);
                throw new IOException("Companion rollback incomplete. Check " + state.resolve(FILE), failure);
            }
            throw failure;
        }
    }

    private static void requireUnchanged(Path root, String name, String expected) throws IOException {
        if (!Objects.equals(read(root, name), expected)) {
            throw new IOException("External changes to " + name + " detected. Restore the expected contents before retrying.");
        }
    }

    private static String read(Path root, String name) throws IOException {
        Path file = root.resolve(name);
        for (Path path = file; !path.equals(root); path = path.getParent()) {
            if (Files.isSymbolicLink(path)) throw new IOException("Symbolic link in companion path " + path);
        }
        return Files.notExists(file, LinkOption.NOFOLLOW_LINKS) ? null : Files.readString(file);
    }

    private static void write(Path root, String name, String content) throws IOException {
        if (content == null) Files.deleteIfExists(root.resolve(name));
        else DatapackExporter.writeToDirectory(root, Map.of(name, content));
    }
}
