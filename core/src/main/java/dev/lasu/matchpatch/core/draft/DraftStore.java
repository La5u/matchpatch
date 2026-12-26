package dev.lasu.matchpatch.core.draft;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.lasu.matchpatch.core.export.DatapackExporter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class DraftStore {
    public static final String DRAFT_FILE = "draft.json";
    public static final String PROJECT_SUFFIX = ".matchpatch.json";
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private DraftStore() {}

    public static void saveDraft(Path stateDir, DraftState draft) throws IOException {
        requireOwnFolder(stateDir);
        write(stateDir, DRAFT_FILE, draft);
    }

    public static Optional<DraftState> loadDraft(Path stateDir) throws IOException {
        Path file = stateDir.resolve(DRAFT_FILE);
        return Files.exists(file) ? Optional.of(read(file)) : Optional.empty();
    }

    public static void clearDraft(Path stateDir) throws IOException {
        requireOwnFolder(stateDir);
        Files.deleteIfExists(stateDir.resolve(DRAFT_FILE));
    }

    /** A linked state folder can belong to another world, whose files would be replaced. */
    public static void requireOwnFolder(Path stateDir) throws IOException {
        if (!Files.exists(stateDir, LinkOption.NOFOLLOW_LINKS)) return;
        Path own = stateDir.toAbsolutePath().getParent().toRealPath().resolve(stateDir.getFileName());
        if (!stateDir.toRealPath().equals(own)) {
            throw new IOException("This world's " + stateDir.getFileName() + " folder is a link. Replace it with a real folder.");
        }
    }

    /** Never replaces another project: a taken name gets a number, unless that file already holds the same edits. */
    public static synchronized Path exportProject(Path projectsDir, String name, DraftState draft) throws IOException {
        Objects.requireNonNull(draft, "draft");
        String base = sanitizeName(name);
        Path file = projectsDir.resolve(base + PROJECT_SUFFIX);
        for (int i = 2; Files.exists(file, LinkOption.NOFOLLOW_LINKS); i++) {
            if (sameEdits(file, draft)) return file;
            file = projectsDir.resolve(base + "-" + i + PROJECT_SUFFIX);
        }
        write(projectsDir, file.getFileName().toString(), draft);
        return file;
    }

    private static boolean sameEdits(Path file, DraftState draft) {
        try {
            DraftState old = read(file);
            return new DraftState(old.plan(), old.everyCompatEdits(), old.almostUnifiedEdits(), old.format(),
                    draft.savedAtEpochMs(), draft.base()).equals(draft);
        } catch (IOException e) {
            return false;
        }
    }

    /** Reads the given path as is. Resolve names received from a client through {@link #sanitizeName} first. */
    public static DraftState importProject(Path file) throws IOException {
        return read(file);
    }

    public static List<String> listProjects(Path projectsDir) throws IOException {
        if (!Files.isDirectory(projectsDir)) {
            return List.of();
        }
        try (var files = Files.list(projectsDir)) {
            return files.filter(Files::isRegularFile).map(file -> file.getFileName().toString())
                    .filter(name -> name.endsWith(PROJECT_SUFFIX))
                    .map(name -> name.substring(0, name.length() - PROJECT_SUFFIX.length()))
                    // Other names could not be resolved again through sanitizeName.
                    .filter(name -> !name.isEmpty() && name.equals(strip(name)))
                    .sorted().toList();
        }
    }

    public static String sanitizeName(String name) {
        String result = name == null ? "" : strip(name);
        if (result.isEmpty()) {
            throw new IllegalArgumentException("Project names need at least one letter, digit, underscore or hyphen");
        }
        return result;
    }

    private static String strip(String name) {
        return name.replaceAll("[^a-zA-Z0-9_-]", "");
    }

    private static void write(Path dir, String name, DraftState draft) throws IOException {
        Objects.requireNonNull(draft, "draft");
        DatapackExporter.writeToDirectory(dir, Map.of(name, JSON.toJson(draft) + "\n"));
    }

    private static DraftState read(Path file) throws IOException {
        String json = Files.readString(file);
        DraftState draft;
        try {
            draft = JSON.fromJson(json, DraftState.class);
        } catch (RuntimeException e) {
            // Gson wraps exceptions from record constructors in a plain RuntimeException.
            throw new IOException("Invalid Match & Patch project in " + file, e);
        }
        if (draft == null) {
            throw new IOException("Invalid Match & Patch project in " + file);
        }
        return draft;
    }
}
