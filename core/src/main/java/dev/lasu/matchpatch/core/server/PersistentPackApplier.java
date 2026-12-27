package dev.lasu.matchpatch.core.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.KubeJSExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.model.MinecraftVersion;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public final class PersistentPackApplier implements PackApplier {
    public static final String PACK_NAME = "matchpatch_generated";
    private static final String KUBEJS_DATA = "kubejs/data";
    /** Relative to the world directory (the parent of its datapacks folder), so each world keeps its own history. */
    private static final String STATE_FILE = ".matchpatch/state.json";
    private static final String GLOBAL_STATE_FILE = ".matchpatch/global-state.json";
    private static final String EDITED = ".matchpatch/edited/";
    private static final int MAX_OLDER_STEPS = 99;
    /** Characters of saved plans. Without a limit, 100 applies of a huge patch would make every save slow. */
    private static final int MAX_OLDER_SIZE = 8 << 20;
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    @FunctionalInterface
    public interface Reload {
        RegistrySnapshot reload(Path generatedPack);
    }

    /** {@code world} is the pack path of the world a local revision belongs to, even when it generated no pack. */
    private record Revision(PatchPlan plan, String format, String target, String generatedPack,
                            Map<String, String> files, Map<String, RecipeInfo> originals, String world) {}
    /** An older undo step. Its files are generated when it is restored, because the recipes can differ until then. */
    private record Step(PatchPlan plan, String format, String target, String generatedPack, int size,
                        String world) {
        private static Step of(Revision revision) {
            return revision == null ? new Step(null, null, null, null, 0, null)
                    : new Step(revision.plan(), revision.format(), revision.target(), revision.generatedPack(),
                            JSON.toJson(revision.plan()).length(), revision.world());
        }
    }

    /**
     * {@code older} lists the steps before {@code previous}, newest first. After an undo there is no generated previous
     * revision ({@code stepNext}), so the next undo restores the first older step.
     */
    private record Saved(PatchPlan plan, PatchPlan previousPlan, String format, String target,
                         List<String> writtenFiles, Revision active, Revision previous, boolean canUndo,
                         List<Step> older, boolean stepNext) {
        private Saved {
            older = older == null ? List.of() : List.copyOf(older);
        }

        private static Saved of(Revision active, Revision previous, boolean canUndo, List<Step> older) {
            return of(active, previous, canUndo, older, false);
        }

        private static Saved of(Revision active, Revision previous, boolean canUndo, List<Step> older, boolean stepNext) {
            return new Saved(active == null ? null : active.plan(), previous == null ? null : previous.plan(),
                    active == null ? null : active.format(), active == null ? null : active.target(),
                    List.copyOf(files(active).keySet()), active, previous, canUndo, older, stepNext);
        }

        /** The same undo steps with another active revision. */
        private Saved withActive(Revision next) {
            return of(next, previous, canUndo, older, stepNext);
        }

        /** A new active revision that can be undone to the current one. */
        private Saved then(Revision next) {
            var steps = new ArrayList<Step>();
            if (canUndo && !stepNext) steps.add(Step.of(previous));
            steps.addAll(older);
            int kept = 0;
            long size = 0;
            while (kept < Math.min(steps.size(), MAX_OLDER_STEPS)) {
                size += steps.get(kept).size();
                if (size > MAX_OLDER_SIZE) break;
                kept++;
            }
            return of(next, active, true, steps.subList(0, kept));
        }
    }

    private final Path game;
    private final Path worldPack;
    private final Path stateRoot;
    private final Reload reload;
    private RegistrySnapshot snapshot;
    private Saved saved;
    private Saved hashed;
    private String hash;

    public PersistentPackApplier(Path game, Path worldDatapacks, RegistrySnapshot snapshot, Reload reload) throws IOException {
        this.game = game.toRealPath();
        // Launchers can pass a symlinked game directory. Resolve only that part, so links below it are still refused.
        Path givenGame = game.toAbsolutePath().normalize();
        Path datapacks = worldDatapacks.toAbsolutePath().normalize();
        if (datapacks.startsWith(givenGame)) datapacks = this.game.resolve(givenGame.relativize(datapacks));
        this.worldPack = datapacks.resolve(PACK_NAME);
        this.snapshot = snapshot;
        this.reload = reload;
        Path worldDir = datapacks.getParent();
        this.stateRoot = worldDir == null ? this.game : worldDir;
        saved = Saved.of(null, null, false, List.of());
        Path stateFile = stateRoot.resolve(STATE_FILE);
        Path legacyFile = checkedPath(STATE_FILE);
        migrateGlobalState(stateFile, legacyFile);
        if (Files.exists(stateFile, LinkOption.NOFOLLOW_LINKS)) {
            Saved local = read(stateFile);
            if (ownedHere(local.active()) && !global(local.active())) saved = local;
        } else if (!stateFile.equals(legacyFile) && Files.exists(legacyFile, LinkOption.NOFOLLOW_LINKS)) {
            saved = adoptLegacy(read(legacyFile), legacyFile);
        }
        Path globalFile = checkedPath(GLOBAL_STATE_FILE);
        if (saved.active() == null && !saved.canUndo() && Files.exists(globalFile, LinkOption.NOFOLLOW_LINKS)) {
            Saved global = read(globalFile);
            if (global(global.active())) {
                saved = global;
            }
        }
    }

    /** Old versions wrote instance-wide output but stored its manifest inside the world that created it. */
    private void migrateGlobalState(Path stateFile, Path legacyFile) throws IOException {
        Path globalFile = checkedPath(GLOBAL_STATE_FILE);
        if (Files.exists(globalFile, LinkOption.NOFOLLOW_LINKS)) return;
        var candidates = new LinkedHashSet<>(List.of(stateFile, legacyFile));
        Path saves = game.resolve("saves");
        if (Files.isDirectory(saves, LinkOption.NOFOLLOW_LINKS)) {
            try (var worlds = Files.list(saves)) {
                worlds.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                        .map(path -> path.resolve(STATE_FILE)).forEach(candidates::add);
            }
        }
        var owners = new LinkedHashMap<Path, Saved>();
        var matching = new LinkedHashMap<Path, Saved>();
        for (Path candidate : candidates) {
            if (Files.isSymbolicLink(candidate.getParent())
                    || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) continue;
            Saved old;
            try {
                old = read(candidate);
            } catch (IOException | RuntimeException e) {
                if (candidate.equals(stateFile) || candidate.equals(legacyFile)) throw e;
                continue;
            }
            if (!global(old.active()) || old.writtenFiles().isEmpty()) continue;
            owners.put(candidate, old);
            if (onDisk(old.active().files())) matching.put(candidate, old);
        }
        var candidatesToMigrate = matching.isEmpty() ? owners : matching;
        if (candidatesToMigrate.size() > 1) {
            throw new IOException("Multiple worlds claim the same Match & Patch global files");
        }
        for (var entry : candidatesToMigrate.entrySet()) {
            moveState(entry.getValue(), game, entry.getKey());
        }
    }

    /** Whether a generated pack is the one in this world's datapacks folder, however each path is spelled. */
    public static boolean isWorldPack(Path pack, Path worldDatapacks) {
        try {
            return pack.endsWith(PACK_NAME) && Files.isSameFile(pack.getParent(), worldDatapacks);
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean global(Revision revision) {
        return revision != null && !"world".equals(revision.target());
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
     * Move a legacy world revision only when it belongs to this world.
     */
    private Saved adoptLegacy(Saved legacy, Path legacyFile) throws IOException {
        if (!ownedHere(legacy.active()) || global(legacy.active())) {
            return Saved.of(null, null, false, List.of());
        }
        Saved adopted = ownedHere(legacy.previous()) ? legacy : Saved.of(legacy.active(), null, false, List.of());
        writeState(adopted);
        Files.deleteIfExists(legacyFile);
        return adopted;
    }

    private boolean ownedHere(Revision revision) {
        return revision == null || global(revision) || revision.files().isEmpty()
                || displayPath(worldPack).equals(revision.generatedPack());
    }

    private void writeState(Saved state) throws IOException {
        boolean wasGlobal = global(saved.active());
        Path previous = statePath(wasGlobal ? game : stateRoot, wasGlobal);
        boolean global = global(state.active());
        Path root = global ? game : stateRoot;
        Path destination = statePath(root, global);
        if (previous.equals(destination)) {
            DatapackExporter.writeToDirectory(root, Map.of(global ? GLOBAL_STATE_FILE : STATE_FILE, JSON.toJson(state)));
        } else if (state.active() == null && !state.canUndo() && wasGlobal) {
            DatapackExporter.writeToDirectory(game, Map.of(GLOBAL_STATE_FILE, JSON.toJson(state)));
        } else {
            moveState(state, root, previous);
        }
    }

    private static Path statePath(Path root, boolean global) {
        return root.resolve(global ? GLOBAL_STATE_FILE : STATE_FILE);
    }

    private static void moveState(Saved state, Path root, Path previous) throws IOException {
        String filename = global(state.active()) ? GLOBAL_STATE_FILE : STATE_FILE;
        Path destination = root.resolve(filename);
        boolean existed = Files.exists(destination, LinkOption.NOFOLLOW_LINKS);
        String original = existed ? Files.readString(destination) : null;
        DatapackExporter.writeToDirectory(root, Map.of(filename, JSON.toJson(state)));
        try {
            Files.deleteIfExists(previous);
        } catch (IOException failure) {
            try {
                if (existed) DatapackExporter.writeToDirectory(root, Map.of(filename, original));
                else Files.deleteIfExists(destination);
            } catch (IOException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
    }

    /** Identifies the active patch and its undo steps, for telling whether any of them changed. */
    synchronized String history() {
        if (hashed != saved) {
            hash = UUID.nameUUIDFromBytes(JSON.toJson(saved).getBytes(StandardCharsets.UTF_8)).toString();
            hashed = saved;
        }
        return hash;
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
        if (MinecraftVersion.of(snapshot.mcVersion()) == MinecraftVersion.V1_21_1) {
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
                live.brokenTags(), live.nestedTags(), live.fluids());
    }

    @Override
    public ApplyResult apply(String format, PatchPlan plan) {
        return apply(format, null, plan);
    }

    @Override
    public synchronized ApplyResult apply(String format, String target, PatchPlan plan) {
        RegistrySnapshot source = exportSnapshot(snapshot);
        List<String> warnings = DatapackExporter.rewriteWarnings(source, plan);
        Revision revision = generate(source, format, target, plan);
        var files = revision.files();
        Revision active = saved.active();
        boolean sameOutput = active == null ? files.isEmpty()
                : files.equals(active.files()) && format.equals(active.format()) && revision.target().equals(active.target());
        if (sameOutput && (!onDisk(files) || !verify(snapshot, revision).failures().isEmpty())) {
            // Someone deleted or edited a managed file: rewrite it, but keep the real undo target.
            return change(saved.withActive(revision), warnings);
        }
        if (sameOutput) {
            // Same bytes on disk: skip the write and /reload, and keep the real undo target.
            if (active != null && !active.plan().equals(plan)) {
                Saved next = saved.withActive(revision);
                try {
                    writeState(next);
                } catch (IOException e) {
                    throw new UncheckedIOException(e.getMessage(), e);
                }
                saved = next;
            }
            return new ApplyResult(true, saved.writtenFiles(), false, null, warnings, ApplyResult.NO_CHANGES);
        }
        return change(saved.then(revision), warnings);
    }

    /** Generates the files for a plan without writing them. */
    private Revision generate(RegistrySnapshot source, String format, String target, PatchPlan plan) {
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
        return new Revision(plan, format, target, generatedPack == null ? null : displayPath(generatedPack),
                files, originals, "world".equals(target) ? displayPath(worldPack) : null);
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
        RegistrySnapshot source = exportSnapshot(snapshot);
        var older = saved.older();
        Revision target;
        if (saved.stepNext()) {
            target = restore(older.get(0), source);
            older = older.subList(1, older.size());
        } else {
            if (!ownedHere(saved.previous())) throw otherWorld();
            target = saved.previous();
        }
        List<String> warnings = target == null ? List.of() : DatapackExporter.rewriteWarnings(source, target.plan());
        return change(Saved.of(target, null, !older.isEmpty(), older, !older.isEmpty()), warnings);
    }

    /** Its files must not appear in this world, and dropping the step would lose that world's history. */
    private static IllegalArgumentException otherWorld() {
        return new IllegalArgumentException("The previous patch belongs to another world. Undo it there, or use Reset All.");
    }

    private Revision restore(Step step, RegistrySnapshot source) {
        if (step.plan() == null) return null;
        boolean local = "world".equals(step.target());
        String owner = step.world() != null ? step.world() : step.generatedPack();
        if (local && owner != null && !displayPath(worldPack).equals(owner)) throw otherWorld();
        Revision restored;
        try {
            restored = generate(source, step.format(), step.target(), step.plan());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The previous patch no longer fits this modpack: " + e.getMessage(), e);
        }
        // Before 0.1.3 a step without files did not say whose it was. It is safe anywhere while it stays empty.
        if (local && owner == null && !restored.files().isEmpty()) throw otherWorld();
        return restored;
    }

    @Override
    public synchronized ApplyResult reset() {
        return change(Saved.of(null, null, false, List.of()), List.of());
    }

    /** Recheck a saved revision against the latest scan without writing files or triggering a reload. */
    public synchronized List<String> activeIssues() {
        if (saved.active() == null) return List.of();
        try {
            return verify(snapshot, saved.active()).unconfirmed();
        } catch (IllegalArgumentException ex) {
            return List.of("Cannot reconstruct the active recipe changes: " + ex.getMessage());
        }
    }

    private static ApplyVerification verify(RegistrySnapshot live, Revision revision) {
        return ApplyVerification.verify(live, revision.plan(), revision.originals(), revision.format());
    }

    private ApplyResult change(Saved next, List<String> warnings) {
        Saved visible = next;
        try {
            if (next.active() != null && global(next.active()) != global(saved.active())) {
                Path destination = statePath(global(next.active()) ? game : stateRoot, global(next.active()));
                if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                    Saved existing = read(destination);
                    if (existing.active() != null || existing.canUndo()) {
                        throw new IOException("A separate revision already exists for that scope. Undo or reset the current revision first.");
                    }
                }
            } else if (next.active() == null && !next.canUndo() && !global(saved.active())) {
                Path other = checkedPath(GLOBAL_STATE_FILE);
                if (Files.exists(other, LinkOption.NOFOLLOW_LINKS)) {
                    Saved global = read(other);
                    if (global(global.active())) visible = global;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }
        var before = files(saved.active());
        var after = files(next.active());
        var paths = new LinkedHashSet<>(saved.writtenFiles());
        paths.addAll(after.keySet());
        var backup = new LinkedHashMap<String, String>();
        var edited = new LinkedHashMap<String, String>();
        try {
            for (String name : paths) {
                Path path = checkedPath(name);
                if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                    if (!before.containsKey(name)) {
                        throw new IOException("File already exists outside the Match & Patch manifest: " + path);
                    }
                    String content = Files.readString(path);
                    backup.put(name, content);
                    if (!content.equals(before.get(name)) && !content.equals(after.get(name))) edited.put(name, content);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }

        try {
            if (!edited.isEmpty()) {
                warnings = new ArrayList<>(warnings);
                warnings.add(0, "Copied " + edited.size() + " generated file" + (edited.size() == 1 ? "" : "s")
                        + " you had edited to " + keepEdited(edited));
            }
            replaceFiles(Set.copyOf(saved.writtenFiles()), after);
            RegistrySnapshot live = reload.reload(packPath(next.active()));
            var verification = next.plan() == null ? null : verify(live, next.active());
            if (verification != null && !verification.failures().isEmpty()) {
                throw new IllegalStateException(String.join("; ", verification.failures()));
            }
            writeState(next);
            saved = visible;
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

    /** Someone changed these files by hand, and this action replaces or deletes them. */
    private String keepEdited(Map<String, String> edited) throws IOException {
        long stamp = System.currentTimeMillis();
        while (Files.exists(stateRoot.resolve(EDITED + stamp))) stamp++;
        String folder = EDITED + stamp;
        var copies = new LinkedHashMap<String, String>();
        edited.forEach((name, content) -> copies.put(folder + "/" + name.replace(":", "").replaceFirst("^/+", ""), content));
        DatapackExporter.writeToDirectory(stateRoot, copies);
        return displayPath(stateRoot.resolve(folder));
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
