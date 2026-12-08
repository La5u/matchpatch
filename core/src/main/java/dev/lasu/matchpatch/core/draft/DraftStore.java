package dev.lasu.matchpatch.core.draft;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.lasu.matchpatch.core.export.DatapackExporter;

import java.io.IOException;
import java.nio.file.Files;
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
        write(stateDir, DRAFT_FILE, draft);
    }

    public static Optional<DraftState> loadDraft(Path stateDir) throws IOException {
        Path file = stateDir.resolve(DRAFT_FILE);
        return Files.exists(file) ? Optional.of(read(file)) : Optional.empty();
    }

    public static void clearDraft(Path stateDir) throws IOException {
        Files.deleteIfExists(stateDir.resolve(DRAFT_FILE));
    }

    public static Path exportProject(Path projectsDir, String name, DraftState draft) throws IOException {
        String fileName = sanitizeName(name) + PROJECT_SUFFIX;
        write(projectsDir, fileName, draft);
        return projectsDir.resolve(fileName);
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
