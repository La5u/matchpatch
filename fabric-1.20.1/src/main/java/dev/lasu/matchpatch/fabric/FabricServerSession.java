package dev.lasu.matchpatch.fabric;

import dev.lasu.matchpatch.core.server.AuditWorkspace;
import net.minecraft.world.level.storage.LevelResource;
import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.PlanCollisionChecker;
import dev.lasu.matchpatch.core.analyze.RecipeCollisionFinding;
import dev.lasu.matchpatch.core.analyze.Summary;
import dev.lasu.matchpatch.core.config.AlmostUnifiedConfig;
import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.AlmostUnifiedState;
import dev.lasu.matchpatch.core.config.CompanionConfigBackup;
import dev.lasu.matchpatch.core.config.EveryCompatConfig;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.config.EveryCompatState;
import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.draft.DraftStore;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.core.server.ApplyResult;
import dev.lasu.matchpatch.core.server.ApplyState;
import dev.lasu.matchpatch.core.server.ApplyVerification;
import dev.lasu.matchpatch.core.server.PersistentPackApplier;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** One per running server. Actions run on a worker because a resource reload needs the server thread. */
final class FabricServerSession {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long SHUTDOWN_SECONDS = 60;
    private static final int SHOWN_ISSUES = 3;
    private static final String BUSY = "Match & Patch is still working on another request. Try again shortly.";
    /** Only used on the server thread. */
    private static FabricServerSession instance;
    /** Companion config bytes as Minecraft loaded them, captured before this JVM first changes them. Worker only. */
    private static Map<String, Optional<byte[]>> loadedCompanions;

    private final MinecraftServer server;
    private final AuditWorkspace workspace;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Match & Patch");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean busy = new AtomicBoolean();
    // The fields below belong to the worker.
    private PersistentPackApplier applier;
    private RegistrySnapshot snapshot;
    private AuditReport report;

    private record CompanionResult(List<String> saved, List<String> skipped, List<String> failed) {
        String describe() {
            var parts = new ArrayList<String>();
            if (!saved.isEmpty()) parts.add("Saved " + String.join(" and ", saved) + " settings. Restart Minecraft to use them.");
            skipped.forEach(name -> parts.add(name + " is not installed, so its settings were skipped."));
            parts.addAll(failed);
            return String.join(" ", parts);
        }
    }

    private FabricServerSession(MinecraftServer server) {
        this.server = server;
        this.workspace = new AuditWorkspace(server.getWorldPath(LevelResource.ROOT));
    }

    static void start(MinecraftServer server) {
        instance = new FabricServerSession(server);
    }

    static FabricServerSession current(MinecraftServer server) {
        return instance != null && instance.server == server ? instance : null;
    }

    static void stop(MinecraftServer server) {
        FabricServerSession stopping = current(server);
        if (stopping == null) {
            return;
        }
        instance = null;
        stopping.worker.shutdown();
        // A running apply still needs this thread, either to finish or to restore the previous files.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SHUTDOWN_SECONDS);
        stopping.server.managedBlock(() -> stopping.worker.isTerminated() || System.nanoTime() > deadline);
    }

    void open(ServerPlayer player) {
        CommandSourceStack source = player.createCommandSourceStack();
        var connection = player.connection;
        run(source, () -> {
            scan();
            byte[] payload = PayloadCodec.encodeGzip(payload());
            withPlayer(connection, target -> FabricNetwork.sendOpen(target, payload));
        });
    }

    /** Runs the headless self-test once the server has started, then stops the server. */
    void selfTest(Path out) {
        worker.execute(() -> {
            boolean ok = dev.lasu.matchpatch.core.selftest.SelfTest.run(new dev.lasu.matchpatch.core.selftest.SelfTest.Server() {
                @Override
                public OpenUiPayload open() throws IOException {
                    scan(); return payload();
                }

                @Override
                public ActionResponse handle(ActionRequest request) throws IOException {
                    return process(request);
                }

                @Override
                public RegistrySnapshot snapshot() {
                    return server.submit(() -> FabricRegistryScanner.extract(server)).join();
                }
            }, out);
            LOGGER.info("Match & Patch self-test {}; report in {}", ok ? "passed" : "failed", out);
            server.execute(() -> server.halt(false));
        });
    }

    void status(CommandSourceStack source) {
        if (source.getEntity() == null) {
            // RCON only returns output that is sent before the command ends.
            source.sendSuccess(() -> summary(workspace.analyze(FabricRegistryScanner.extract(server)).summary()), false);
            return;
        }
        run(source, () -> {
            scan();
            Component text = summary(report.summary());
            server.execute(() -> source.sendSuccess(() -> text, false));
        });
    }

    void audit(CommandSourceStack source, String input) {
        run(source, () -> {
            scan();
            Component text = Component.literal(workspace.command(input, applier));
            server.execute(() -> source.sendSuccess(() -> text, false));
        });
    }

    void runCommand(CommandSourceStack source, ActionType type) {
        run(source, () -> {
            ActionResponse response = process(new ActionRequest(type, null, null, null, null, null));
            server.execute(() -> {
                if (response.ok()) {
                    source.sendSuccess(() -> Component.literal(response.message()), true);
                } else {
                    source.sendFailure(Component.literal(response.message()));
                }
            });
        });
    }

    /** The sender's permission was checked when the last chunk arrived. */
    void handle(ServerPlayer player, byte[] payload) {
        if (!busy.compareAndSet(false, true)) {
            FabricNetwork.sendFailure(player, BUSY);
            return;
        }
        var connection = player.connection;
        String name = player.getGameProfile().getName();
        worker.execute(() -> {
            byte[] response;
            try {
                ActionRequest request = PayloadCodec.decodeGzip(payload, ActionRequest.class);
                LOGGER.info("{} requested Match & Patch action {}", name, request.type());
                response = PayloadCodec.encodeGzip(process(request));
                if (response.length > FabricNetwork.MAX_CHUNKS * FabricNetwork.TO_CLIENT_CHUNK) {
                    throw new IllegalArgumentException("The response exceeds the transfer limit. Reopen Match & Patch.");
                }
            } catch (RuntimeException | LinkageError e) {
                response = PayloadCodec.encodeGzip(new ActionResponse(false, describe(e), false, null));
            } finally {
                busy.set(false);
            }
            byte[] result = response;
            withPlayer(connection, target -> FabricNetwork.sendResult(target, result));
        });
    }

    @FunctionalInterface
    private interface Task {
        void run() throws IOException;
    }

    private void run(CommandSourceStack source, Task task) {
        if (!busy.compareAndSet(false, true)) {
            source.sendFailure(Component.literal(BUSY));
            return;
        }
        worker.execute(() -> {
            try {
                task.run();
            } catch (IOException | RuntimeException | LinkageError e) {
                String message = describe(e);
                server.execute(() -> source.sendFailure(Component.literal(message)));
            } finally {
                busy.set(false);
            }
        });
    }

    private void withPlayer(ServerGamePacketListenerImpl connection, Consumer<ServerPlayer> action) {
        server.execute(() -> {
            ServerPlayer player = connection.player;
            if (server.getPlayerList().getPlayer(player.getUUID()) != player) {
                return;
            }
            try {
                action.accept(player);
            } catch (RuntimeException e) {
                player.sendSystemMessage(Component.literal(describe(e)));
            }
        });
    }

    private static String describe(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof IllegalArgumentException && error.getCause() == null) {
            return error.getMessage();
        }
        LOGGER.error("Match & Patch request failed", error);
        return error.getMessage() == null ? "Match & Patch failed. See the server log." : error.getMessage();
    }

    private static Component summary(Summary summary) {
        return Component.literal(("Match & Patch scanned %d mods, %d items and %d recipes."
                + "%n%d untagged items, %d broken tags, %d hardcoded recipe findings."
                + "%n%d recipe conflicts, %d duplicate groups, %d wood gaps."
                + "%nHealth score %d/100.").formatted(summary.modsScanned(), summary.itemsScanned(),
                summary.recipesScanned(), summary.untaggedCount(), summary.brokenTagCount(),
                summary.hardcodedRecipeCount(), summary.collisionCount(), summary.duplicateGroupCount(),
                summary.woodGapCount(), summary.healthScore()).replace("\r", ""));
    }

    private void scan() throws IOException {
        RegistrySnapshot live = server.submit(() -> FabricRegistryScanner.extract(server)).join();
        if (applier == null) {
            applier = FabricPackApplier.create(server, live);
        } else {
            applier.refreshSnapshot(live);
        }
        use(live);
    }

    private void use(RegistrySnapshot live) {
        snapshot = live;
        report = workspace.analyze(live);
    }

    private static Path stateDir() {
        return FabricLoader.getInstance().getGameDir().resolve(".matchpatch");
    }

    private static Path projectsDir() {
        return FabricLoader.getInstance().getGameDir().resolve("matchpatch-projects");
    }

    private static boolean loaded(String mod) {
        return FabricLoader.getInstance().isModLoaded(mod);
    }

    private OpenUiPayload payload() {
        DraftState draft = null;
        String warning = null;
        try {
            draft = DraftStore.loadDraft(workspace.directory()).orElse(null);
            if (draft != null) {
                validate(draft.plan());
            }
        } catch (IOException | IllegalArgumentException e) {
            draft = null;
            LOGGER.warn("Could not load the Match & Patch draft", e);
            warning = "Could not load the saved draft: " + e.getMessage();
        }
        return payload(draft, warning);
    }

    /** Unreadable companion files become warnings so that they cannot block the rest of the screen. */
    private OpenUiPayload payload(DraftState draft, String warning) {
        var warnings = new ArrayList<>(report.warnings());
        if (warning != null) {
            warnings.add(0, warning);
        }
        Path config = FabricLoader.getInstance().getConfigDir();
        EveryCompatState everyCompat;
        try {
            everyCompat = EveryCompatConfig.read(config, loaded("everycomp"));
        } catch (IOException e) {
            warnings.add(0, "Could not read the Every Compat config: " + e.getMessage());
            everyCompat = new EveryCompatState(loaded("everycomp"), false, null, null);
        }
        AlmostUnifiedState almostUnified;
        try {
            almostUnified = AlmostUnifiedConfig.read(config, loaded("almostunified"), false);
        } catch (IOException e) {
            warnings.add(0, "Could not read the Almost Unified config: " + e.getMessage());
            almostUnified = new AlmostUnifiedState(loaded("almostunified"), false, null, null, null);
        }
        var shown = new AuditReport(report.mcVersion(), report.loader(), report.tagNamespace(), report.summary(),
                report.untaggedLookalikes(), report.hardcodedRecipes(), report.duplicateGroups(), report.woodMatrix(),
                report.recipeCollisions(), report.brokenTags(), List.copyOf(warnings));
        ApplyState state = applier.state(snapshot);
        String targetId = workspace.target(state);
        String target = state.availableTargets().stream().filter(option -> option.id().equals(targetId))
                .map(option -> option.label() + " (" + option.path() + ")").findFirst().orElse(targetId);
        String format = draft != null ? draft.format() : state.format() != null ? state.format() : "datapack";
        return new OpenUiPayload(shown, state, draft, everyCompat, almostUnified, loaded("kubejs"), target, format,
                UiSyncPayload.buildRecipeGrids(applier.exportSnapshot(snapshot), report, state.plan()), hasCompanionBackup(),
                UiSyncPayload.Diagnostics.gather(snapshot, state, stateDir().getParent(),
                        server.submit(() -> FabricRegistryScanner.overrides(server)).join()), revision());
    }

    private String revision() {
        return workspace.revision(applier, stateDir(), FabricLoader.getInstance().getConfigDir());
    }

    /** Refuses a request from a screen that no longer matches the server, and tells the sender the new revision. */
    private ActionResponse process(ActionRequest request) {
        ActionResponse conflict = request.conflict(revision());
        if (conflict != null) return conflict;
        ActionResponse response;
        try {
            response = act(request);
        } catch (Exception | LinkageError e) {
            response = new ActionResponse(false, describe(e), false, null);
        }
        return request.answer(response, revision());
    }

    private ActionResponse act(ActionRequest request) throws IOException {
        if (request.type() == null) {
            throw new IllegalArgumentException("Unknown Match & Patch action");
        }
        return switch (request.type()) {
            case APPLY, CONFIRM_APPLY -> apply(request);
            case SAVE_DRAFT -> {
                workspace.saveDraft(draft(request), applier);
                yield new ActionResponse(true, "Draft saved.", false, null);
            }
            case CLEAR_DRAFT -> {
                DraftStore.clearDraft(workspace.directory());
                yield refreshed("Draft cleared.", false);
            }
            case UNDO -> {
                scan();
                ApplyResult result = applier.undo();
                use(applier.refreshedSnapshot());
                yield refreshed("Undid the last pack apply. " + describe(result), false);
            }
            case UNDO_COMPANION_CONFIG -> {
                scan();
                boolean restored = restoreCompanions();
                if (!restored) {
                    yield new ActionResponse(false, "No companion config changes to undo.", false, null);
                }
                yield refreshed("Restored companion configs.", companionsChanged());
            }
            case RESET -> {
                scan();
                ApplyResult result = applier.reset();
                use(applier.refreshedSnapshot());
                boolean restored;
                try {
                    restored = restoreCompanions();
                } catch (IOException | RuntimeException e) {
                    // The pack is already reset, so the screen still needs the new state.
                    LOGGER.error("Match & Patch companion config restore failed", e);
                    yield new ActionResponse(false, "Removed every applied fix, but the companion config restore failed: "
                            + describe(e), false, payload());
                }
                yield refreshed((restored ? "Removed every applied fix and restored companion configs. "
                        : "Removed every applied fix. ") + describe(result), companionsChanged());
            }
            case SAVE_COMPANION_CONFIG -> saveCompanionConfig(request);
            case EXPORT_PROJECT -> {
                Path file = DraftStore.exportProject(projectsDir(), request.projectName(), draft(request));
                yield new ActionResponse(true, "Exported to " + projectsDir().getFileName() + "/" + file.getFileName() + ".",
                        false, null);
            }
            case IMPORT_PROJECT -> importProject(request.projectName());
        };
    }

    private ActionResponse refreshed(String message, boolean restart) throws IOException {
        if (report == null) {
            scan();
        }
        return new ActionResponse(true, message.strip(), restart, payload());
    }

    private ActionResponse apply(ActionRequest request) throws IOException {
        DraftState requested = draft(request);
        PatchPlan plan = requested.plan();
        boolean companions = !requested.everyCompatEdits().isEmpty() || !requested.almostUnifiedEdits().isEmpty();
        if (plan == null && !companions) {
            throw new IllegalArgumentException("Nothing is staged.");
        }
        scan();
        ApplyState state = applier.state(snapshot);
        String message = "";
        if (plan != null && !(state.plan() == null && isEmpty(plan))) {
            List<RecipeCollisionFinding> collisions = PlanCollisionChecker.check(applier.exportSnapshot(snapshot), plan);
            if (!collisions.isEmpty() && request.type() != ActionType.CONFIRM_APPLY) {
                return new ActionResponse(true, (describeCollisions(collisions)
                        + " Review before choosing Apply anyway.").strip(), false, null, true);
            }
            workspace.saveDraft(requested, applier);
            ApplyResult result = "kubejs".equals(requested.format()) ? applier.apply("kubejs", plan)
                    : applier.apply("datapack", workspace.target(state), plan);
            if (result.unchanged()) {
                // The applier skipped the write and the reload, so the undo step still points at the real previous fix.
                message = companions ? "" : result.message() + " ";
            } else {
                use(applier.refreshedSnapshot());
                message = "Applied and reloaded. " + describe(result) + " ";
            }
            message += describeCollisions(collisions);
        } else if (!companions) {
            throw new IllegalArgumentException("Nothing is staged.");
        }
        CompanionResult written = writeCompanions(requested);
        message = (message + written.describe()).strip();
        boolean restart = !written.saved().isEmpty();
        if (!written.failed().isEmpty()) {
            // Return the request as the draft so that the unsaved companion edits stay staged.
            return new ActionResponse(false, message, restart, payload(requested, null));
        }
        DraftStore.clearDraft(workspace.directory());
        return refreshed(message, restart);
    }

    private ActionResponse saveCompanionConfig(ActionRequest request) throws IOException {
        DraftState requested = draft(request);
        CompanionResult written = writeCompanions(requested);
        if (written.saved().isEmpty() || !written.failed().isEmpty()) {
            String message = written.describe();
            return new ActionResponse(false, message.isEmpty() ? "No companion settings are staged." : message,
                    !written.saved().isEmpty(), null);
        }
        var saved = DraftStore.loadDraft(workspace.directory());
        if (saved.isPresent()) {
            DraftState old = saved.get();
            DraftStore.saveDraft(workspace.directory(), new DraftState(old.plan(),
                    requested.everyCompatEdits().isEmpty() ? old.everyCompatEdits() : null,
                    requested.almostUnifiedEdits().isEmpty() ? old.almostUnifiedEdits() : null,
                    old.format(), old.savedAtEpochMs(), old.base()));
        }
        return refreshed(written.describe(), true);
    }

    private static boolean hasCompanionBackup() {
        return CompanionConfigBackup.available(stateDir());
    }

    /** Puts back the companion configs saved before the last companion edit, if there are any. */
    private static boolean restoreCompanions() throws IOException {
        rememberLoadedCompanions();
        return CompanionConfigBackup.restoreIfPresent(stateDir(), FabricLoader.getInstance().getConfigDir(), false);
    }

    private static Map<String, Optional<byte[]>> readCompanions() throws IOException {
        Path config = FabricLoader.getInstance().getConfigDir();
        var result = new LinkedHashMap<String, Optional<byte[]>>();
        for (String name : List.of(EveryCompatConfig.FILE_NAME, AlmostUnifiedConfig.UNIFY_FILE)) {
            Path file = config.resolve(name);
            result.put(name, Files.isRegularFile(file) ? Optional.of(Files.readAllBytes(file)) : Optional.empty());
        }
        return result;
    }

    private static void rememberLoadedCompanions() throws IOException {
        if (loadedCompanions == null) {
            loadedCompanions = readCompanions();
        }
    }

    /** Whether the companion configs on disk differ from the ones this game loaded at startup. */
    private static boolean companionsChanged() throws IOException {
        if (loadedCompanions == null) {
            return false;
        }
        Map<String, Optional<byte[]>> now = readCompanions();
        for (var entry : loadedCompanions.entrySet()) {
            Optional<byte[]> current = now.get(entry.getKey());
            if (entry.getValue().isPresent() != current.isPresent()
                    || entry.getValue().isPresent() && !Arrays.equals(entry.getValue().get(), current.get())) {
                return true;
            }
        }
        return false;
    }

    private static CompanionResult writeCompanions(DraftState requested) throws IOException {
        var result = new CompanionResult(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        Path config = FabricLoader.getInstance().getConfigDir();
        EveryCompatEdits everyCompat = requested.everyCompatEdits();
        AlmostUnifiedEdits almostUnified = requested.almostUnifiedEdits();
        if (!everyCompat.isEmpty() && !loaded("everycomp")) {
            result.skipped().add("Every Compat");
            everyCompat = EveryCompatEdits.empty();
        }
        if (!almostUnified.isEmpty() && !loaded("almostunified")) {
            result.skipped().add("Almost Unified");
            almostUnified = AlmostUnifiedEdits.empty();
        }
        if (everyCompat.isEmpty() && almostUnified.isEmpty()) return result;
        try {
            rememberLoadedCompanions();
            CompanionConfigBackup.apply(stateDir(), config, false, everyCompat, almostUnified);
            if (!everyCompat.isEmpty()) result.saved().add("Every Compat");
            if (!almostUnified.isEmpty()) result.saved().add("Almost Unified");
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Could not save companion settings", e);
            result.failed().add("Could not save companion settings: " + e.getMessage());
        }
        return result;
    }

    private ActionResponse importProject(String requestedName) throws IOException {
        String name = DraftStore.sanitizeName(requestedName);
        Path file = projectsDir().resolve(name + DraftStore.PROJECT_SUFFIX);
        if (!Files.isRegularFile(file)) {
            List<String> projects = DraftStore.listProjects(projectsDir());
            throw new IllegalArgumentException("No project named " + name + ". "
                    + (projects.isEmpty() ? "There are no exported projects." : "Available: " + String.join(", ", projects)));
        }
        DraftState project = DraftStore.importProject(file);
        validate(project.plan());
        workspace.saveDraft(project, applier);
        return refreshed("Imported " + name + " as the current draft.", false);
    }

    private static DraftState draft(ActionRequest request) {
        validate(request.plan());
        return new DraftState(request.plan(), request.everyCompatEdits(), request.almostUnifiedEdits(),
                request.format(), System.currentTimeMillis());
    }

    private static boolean isEmpty(PatchPlan plan) {
        return plan.tagAdditions().isEmpty() && plan.recipeRewrites().isEmpty()
                && plan.customConversions().isEmpty() && plan.recipeRemovals().isEmpty();
    }

    private static void validate(PatchPlan plan) {
        if (plan == null) {
            return;
        }
        if (!"1.20.1".equals(plan.mcVersion()) || !"fabric".equals(plan.loader())) {
            throw new IllegalArgumentException("This plan is for " + plan.loader() + " " + plan.mcVersion()
                    + ", expected Fabric 1.20.1");
        }
        plan.tagAdditions().forEach(addition -> {
            requireId(addition.tag(), true);
            addition.items().forEach(item -> requireId(item, true));
        });
        plan.recipeRewrites().forEach(rewrite -> {
            requireId(rewrite.recipeId(), false);
            if (rewrite.hasInput()) {
                if (rewrite.slotIndex() == null) {
                    requireId(rewrite.fromItem(), false);
                } else if (rewrite.slotIndex() < 0 || rewrite.slotIndex() >= 9) {
                    throw new IllegalArgumentException("Recipe slot must be between 0 and 8");
                }
                requireId(rewrite.replacement(), true);
            }
        });
        plan.customConversions().forEach(conversion -> {
            requireId(conversion.id(), false);
            requireId(conversion.inputItem(), false);
            requireId(conversion.outputItem(), false);
        });
        plan.recipeRemovals().forEach(id -> requireId(id, false));
    }

    private static void requireId(String id, boolean allowTag) {
        String plain = id != null && allowTag && id.startsWith("#") ? id.substring(1) : id;
        if (plain == null || ResourceLocation.tryParse(plain) == null) {
            throw new IllegalArgumentException("Invalid ID in the plan: " + id);
        }
    }

    private static String describe(ApplyResult result) {
        var text = new StringBuilder();
        ApplyVerification check = result.verification();
        var issues = new ArrayList<>(result.warnings());
        if (check != null) {
            var counts = new ArrayList<String>();
            count(counts, check.tagAdditions(), "tag additions");
            count(counts, check.recipeRewrites(), "rewrites");
            count(counts, check.recipeRemovals(), "removals");
            count(counts, check.conversions(), "conversions");
            if (!counts.isEmpty()) {
                text.append("Confirmed ").append(String.join(", ", counts)).append('.');
            }
        }
        if (check != null && !check.unconfirmed().isEmpty()) {
            check.unconfirmed().forEach(issue -> LOGGER.warn("Match & Patch apply: {}", issue));
            text.append(" WARNING: Minecraft discarded ").append(check.unconfirmed().size())
                    .append(" applied edit(s), check for a conflicting datapack or mod: ")
                    .append(String.join("; ", check.unconfirmed().subList(0, Math.min(SHOWN_ISSUES, check.unconfirmed().size()))));
            if (check.unconfirmed().size() > SHOWN_ISSUES) {
                text.append("; and ").append(check.unconfirmed().size() - SHOWN_ISSUES).append(" more in the server log");
            }
            text.append('.');
        }
        if (!issues.isEmpty()) {
            issues.forEach(issue -> LOGGER.warn("Match & Patch apply: {}", issue));
            text.append(' ').append(String.join("; ", issues.subList(0, Math.min(SHOWN_ISSUES, issues.size()))));
            if (issues.size() > SHOWN_ISSUES) {
                text.append("; and ").append(issues.size() - SHOWN_ISSUES).append(" more in the server log");
            }
            text.append('.');
        }
        return text.toString();
    }

    private static String describeCollisions(List<RecipeCollisionFinding> collisions) {
        if (collisions.isEmpty()) {
            return "";
        }
        collisions.forEach(finding -> LOGGER.warn("Match & Patch apply creates a recipe conflict: {} vs {} ({})",
                finding.recipeA(), finding.recipeB(), finding.reason()));
        var shown = collisions.stream().limit(SHOWN_ISSUES)
                .map(finding -> finding.recipeA() + " vs " + finding.recipeB()).toList();
        return "WARNING: this plan creates " + collisions.size() + " new recipe conflict(s): " + String.join("; ", shown)
                + (collisions.size() > SHOWN_ISSUES ? "; and " + (collisions.size() - SHOWN_ISSUES) + " more in the server log" : "")
                + ". ";
    }

    private static void count(List<String> output, ApplyVerification.Count count, String label) {
        if (count.requested() > 0) {
            output.add(count.confirmed() + "/" + count.requested() + " " + label);
        }
    }
}
