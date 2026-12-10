package dev.lasu.matchpatch.core.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.KubeJSExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class PersistentPackApplier implements PackApplier {
    public static final String PACK_NAME = "matchpatch_generated";
    private static final String KUBEJS_DATA = "kubejs/data";
    /** Relative to the world directory (the parent of its datapacks folder), so each world keeps its own history. */
    private static final String STATE_FILE = ".matchpatch/state.json";
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    @FunctionalInterface
    public interface Reload {
        RegistrySnapshot reload(Path generatedPack);
    }

    private record Revision(PatchPlan plan, String format, String target, String generatedPack,
                            Map<String, String> files, Map<String, RecipeInfo> originals) {}
    private record Saved(PatchPlan plan, PatchPlan previousPlan, String format, String target,
                         List<String> writtenFiles, Revision active, Revision previous, boolean canUndo) {
        private static Saved of(Revision active, Revision previous, boolean canUndo) {
            return new Saved(active == null ? null : active.plan(), previous == null ? null : previous.plan(),
                    active == null ? null : active.format(), active == null ? null : active.target(),
                    List.copyOf(files(active).keySet()), active, previous, canUndo);
        }
    }

    private final Path game;
    private final Path worldPack;
    private final Path stateRoot;
    private final Reload reload;
    private RegistrySnapshot snapshot;
    private Saved saved;

    public PersistentPackApplier(Path game, Path worldDatapacks, RegistrySnapshot snapshot, Reload reload) throws IOException {
        this.game = game.toRealPath();
        this.worldPack = worldDatapacks.toAbsolutePath().normalize().resolve(PACK_NAME);
        this.snapshot = snapshot;
        this.reload = reload;
        Path worldDir = worldDatapacks.toAbsolutePath().normalize().getParent();
        this.stateRoot = worldDir == null ? this.game : worldDir;
        Path stateFile = stateRoot.resolve(STATE_FILE);
        Path legacyFile = checkedPath(STATE_FILE);
        if (Files.exists(stateFile, LinkOption.NOFOLLOW_LINKS)) {
            saved = read(stateFile);
        } else if (!stateFile.equals(legacyFile) && Files.exists(legacyFile, LinkOption.NOFOLLOW_LINKS)) {
            saved = adoptLegacy(read(legacyFile), legacyFile);
        } else {
            saved = Saved.of(null, null, false);
        }
    }

    private static Saved read(Path stateFile) throws IOException {
        Saved state = JSON.fromJson(Files.readString(stateFile), Saved.class);
        if (state == null || state.writtenFiles() == null
                || !new LinkedHashSet<>(state.writtenFiles()).equals(files(state.active()).keySet())) {
            throw new IOException("Invalid Match & Patch state in " + stateFile);
        }
        return state;
    }

    /**
     * Older builds kept one instance-wide state file, so any world could delete another world's pack.
     * Only take it over when its revisions belong to this world (or to a global target), then move it here.
     */
    private Saved adoptLegacy(Saved legacy, Path legacyFile) throws IOException {
        if (!ownedHere(legacy.active())) {
            return Saved.of(null, null, false);
        }
        Saved adopted = ownedHere(legacy.previous()) ? legacy : Saved.of(legacy.active(), null, false);
        writeState(adopted);
        Files.deleteIfExists(legacyFile);
        return adopted;
    }

    private boolean ownedHere(Revision revision) {
        return revision == null || !"world".equals(revision.target())
                || displayPath(worldPack).equals(revision.generatedPack());
    }

    private void writeState(Saved state) throws IOException {
        DatapackExporter.writeToDirectory(stateRoot, Map.of(STATE_FILE, JSON.toJson(state)));
    }

    @Override
    public synchronized ApplyState state(RegistrySnapshot ignored) {
        var targets = targets();
        return new ApplyState(saved.plan(), saved.canUndo(), saved.target(), saved.format(),
                snapshot.kubejsInstalled(), List.copyOf(targets.values()));
    }

    private Map<String, ApplyState.Target> targets() {
        var targets = new LinkedHashMap<String, ApplyState.Target>();
        targets.put("world", new ApplyState.Target("world", "This World", displayPath(worldPack)));
        addGlobalTarget(targets, "config/paxi/datapacks");
        // OpenLoader 1.21.1 uses packs/ by default. Some installations configure data/ as an extra source.
        if ("1.21.1".equals(snapshot.mcVersion())) {
            addGlobalTarget(targets, "config/openloader/packs");
        }
        addGlobalTarget(targets, "config/openloader/data");
        addGlobalTarget(targets, "global_packs/required_data");
        if (snapshot.kubejsInstalled()) {
            targets.put(KUBEJS_DATA, new ApplyState.Target(KUBEJS_DATA, "Whole Modpack (Global)", KUBEJS_DATA));
        }
        return targets;
    }

    private void addGlobalTarget(Map<String, ApplyState.Target> targets, String path) {
        if (Files.isDirectory(game.resolve(path))) {
            targets.put(path, new ApplyState.Target(path, "Whole Modpack (Global)", path + "/" + PACK_NAME));
        }
    }

    @Override
    public synchronized void refreshSnapshot(RegistrySnapshot live) {
        snapshot = live;
    }

    private String displayPath(Path path) {
        Path stored = path.startsWith(game) ? game.relativize(path) : path;
        return stored.toString().replace(path.getFileSystem().getSeparator(), "/");
    }

    @Override
    public synchronized RegistrySnapshot refreshedSnapshot() {
        return snapshot;
    }

    @Override
    public synchronized RegistrySnapshot exportSnapshot(RegistrySnapshot live) {
        if (saved.active() == null || saved.active().originals().isEmpty()) {
            return live;
        }
        var recipes = new LinkedHashMap<String, RecipeInfo>();
        live.recipes().forEach(recipe -> recipes.put(recipe.id(), recipe));
        recipes.putAll(saved.active().originals());
        return new RegistrySnapshot(live.mcVersion(), live.loader(), live.tagNamespace(), live.generatedAt(),
                live.mods(), live.items(), live.tags(), List.copyOf(recipes.values()), live.skippedRecipes(), live.warnings(),
                live.brokenTags());
    }

    @Override
    public ApplyResult apply(String format, PatchPlan plan) {
        return apply(format, null, plan);
    }

    @Override
    public synchronized ApplyResult apply(String format, String target, PatchPlan plan) {
        if (!snapshot.mcVersion().equals(plan.mcVersion())) {
            throw new IllegalArgumentException("The patch plan targets a different Minecraft version");
        }
        if ("kubejs".equals(format) && !snapshot.kubejsInstalled()) {
            throw new IllegalArgumentException("Install KubeJS to apply this format, or choose Datapack.");
        }
        Map<String, ApplyState.Target> targets = targets();
        if (target == null) {
            target = "kubejs".equals(format) ? KUBEJS_DATA : "world";
        }
        if (!targets.containsKey(target) || ("kubejs".equals(format) && !KUBEJS_DATA.equals(target))) {
            throw new IllegalArgumentException("Apply target is unavailable for " + format + ": " + target);
        }

        RegistrySnapshot source = exportSnapshot(snapshot);
        List<String> warnings = DatapackExporter.rewriteWarnings(source, plan);
        Map<String, String> files = new LinkedHashMap<>();
        Path generatedPack = null;
        switch (format) {
            case "datapack" -> {
                Map<String, String> pack = DatapackExporter.export(source, plan);
                if (pack.size() > 1) {
                    if (KUBEJS_DATA.equals(target)) {
                        pack.forEach((name, content) -> {
                            if (name.startsWith("data/")) files.put("kubejs/" + name, content);
                        });
                    } else {
                        generatedPack = "world".equals(target) ? worldPack : game.resolve(target).resolve(PACK_NAME);
                        String prefix = displayPath(generatedPack) + "/";
                        pack.forEach((name, content) -> files.put(prefix + name, content));
                    }
                }
            }
            case "kubejs" -> files.putAll(KubeJSExporter.export(source, plan));
            default -> throw new IllegalArgumentException("Expected format datapack or kubejs");
        }

        Set<String> touched = new LinkedHashSet<>(plan.recipeRemovals());
        plan.recipeRewrites().forEach(rewrite -> touched.add(rewrite.recipeId()));
        plan.customConversions().forEach(conversion -> touched.add(conversion.id()));
        Map<String, RecipeInfo> originals = source.recipes().stream().filter(recipe -> touched.contains(recipe.id()))
                .collect(Collectors.toMap(RecipeInfo::id, recipe -> recipe));
        Revision revision = new Revision(plan, format, target, generatedPack == null ? null : displayPath(generatedPack),
                files, originals);
        Revision active = saved.active();
        boolean sameOutput = active == null ? files.isEmpty()
                : files.equals(active.files()) && format.equals(active.format()) && target.equals(active.target());
        if (sameOutput && !onDisk(files)) {
            // Someone deleted or edited a managed file: rewrite it, but keep the real undo target.
            return change(Saved.of(revision, saved.previous(), saved.canUndo()), warnings);
        }
        if (sameOutput) {
            // Same bytes on disk: skip the write and /reload, and keep the real undo target.
            if (active != null && !active.plan().equals(plan)) {
                Saved next = Saved.of(revision, saved.previous(), saved.canUndo());
                try {
                    writeState(next);
                } catch (IOException e) {
                    throw new UncheckedIOException(e.getMessage(), e);
                }
                saved = next;
            }
            return new ApplyResult(true, saved.writtenFiles(), false, null, warnings, ApplyResult.NO_CHANGES);
        }
        return change(Saved.of(revision, saved.active(), true), warnings);
    }

    /** True when every managed file exists on disk with exactly the generated bytes. */
    private boolean onDisk(Map<String, String> files) {
        try {
            for (var entry : files.entrySet()) {
                Path path = checkedPath(entry.getKey());
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                        || !Arrays.equals(Files.readAllBytes(path), entry.getValue().getBytes(StandardCharsets.UTF_8))) {
                    return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public synchronized ApplyResult undo() {
        if (!saved.canUndo()) {
            throw new IllegalArgumentException("There is no apply to undo");
        }
        Revision previous = saved.previous();
        List<String> warnings = previous == null ? List.of()
                : DatapackExporter.rewriteWarnings(exportSnapshot(snapshot), previous.plan());
        return change(Saved.of(previous, null, false), warnings);
    }

    @Override
    public synchronized ApplyResult reset() {
        return change(Saved.of(null, null, false), List.of());
    }

    private ApplyResult change(Saved next, List<String> warnings) {
        var before = files(saved.active());
        var after = files(next.active());
        var paths = new LinkedHashSet<>(saved.writtenFiles());
        paths.addAll(after.keySet());
        var backup = new LinkedHashMap<String, String>();
        try {
            for (String name : paths) {
                Path path = checkedPath(name);
                if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                    if (!before.containsKey(name)) {
                        throw new IOException("File already exists outside the Match & Patch manifest: " + path);
                    }
                    String content = Files.readString(path);
                    backup.put(name, content);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }

        try {
            replaceFiles(Set.copyOf(saved.writtenFiles()), after);
            RegistrySnapshot live = reload.reload(packPath(next.active()));
            var verification = next.plan() == null ? null : ApplyVerification.verify(live, next.plan());
            writeState(next);
            saved = next;
            snapshot = live;
            return new ApplyResult(true, next.writtenFiles(), true, verification, warnings);
        } catch (IOException | RuntimeException e) {
            try {
                replaceFiles(paths, backup);
                snapshot = reload.reload(packPath(saved.active()));
            } catch (IOException | RuntimeException rollback) {
                e.addSuppressed(rollback);
                throw new IllegalStateException("Could not apply or restore Match & Patch files. Check the server log.", e);
            }
            throw new IllegalStateException("Match & Patch restored the previous files after apply failed: " + e.getMessage(), e);
        }
    }

    private void replaceFiles(Set<String> old, Map<String, String> next) throws IOException {
        var local = new LinkedHashMap<String, String>();
        var world = new LinkedHashMap<String, String>();
        for (var entry : next.entrySet()) {
            Path path = checkedPath(entry.getKey());
            if (path.startsWith(game)) {
                local.put(game.relativize(path).toString(), entry.getValue());
            } else {
                world.put(worldPack.relativize(path).toString(), entry.getValue());
            }
        }
        if (!local.isEmpty()) DatapackExporter.writeToDirectory(game, local);
        if (!world.isEmpty()) DatapackExporter.writeToDirectory(worldPack, world);
        var packRoots = new LinkedHashSet<Path>();
        for (String name : old) {
            if (name.endsWith("/" + PACK_NAME + "/pack.mcmeta")) {
                packRoots.add(checkedPath(name).getParent());
            }
        }
        for (String name : old) {
            if (!next.containsKey(name)) {
                Path file = checkedPath(name);
                Files.deleteIfExists(file);
                for (Path root : packRoots) {
                    if (file.startsWith(root)) pruneEmptyDirectories(file.getParent(), root);
                }
            }
        }
    }

    private static void pruneEmptyDirectories(Path path, Path root) throws IOException {
        for (Path dir = path; dir.startsWith(root); dir = dir.getParent()) {
            try {
                Files.deleteIfExists(dir);
            } catch (java.nio.file.DirectoryNotEmptyException ignored) {
                break;
            }
        }
    }

    private Path checkedPath(String name) throws IOException {
        Path path = game.resolve(name).normalize();
        Path root = path.startsWith(game) ? game : worldPack;
        if (!path.startsWith(root) || path.equals(root) || !path.equals(game.resolve(name))) {
            throw new IOException("Invalid Match & Patch file path: " + name);
        }
        for (Path parent = path; parent != null && !parent.equals(game); parent = parent.getParent()) {
            if (Files.isSymbolicLink(parent)) {
                throw new IOException("Match & Patch file path contains a symbolic link: " + parent);
            }
        }
        return path;
    }

    private Path packPath(Revision revision) {
        return revision == null || revision.generatedPack() == null ? null : game.resolve(revision.generatedPack());
    }

    private static Map<String, String> files(Revision revision) {
        return revision == null ? Map.of() : revision.files();
    }
}
