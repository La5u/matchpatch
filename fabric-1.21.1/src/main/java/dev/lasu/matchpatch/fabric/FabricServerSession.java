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
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.server.ApplyResult;
import dev.lasu.matchpatch.core.server.ApplyState;
import dev.lasu.matchpatch.core.server.ApplyVerification;
import dev.lasu.matchpatch.core.server.PersistentPackApplier;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * One per running server. Every session action runs on one worker thread, in order, so nothing races on the
 * applier and nothing heavy runs on the server tick thread. The worker only borrows the server thread for
 * short registry reads; nothing on the server thread ever waits for the worker except the bounded shutdown.
 */
public final class FabricServerSession {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String BUSY = "Match & Patch is busy with earlier requests. Try again in a moment.";
    private static final int MAX_QUEUED = 4;
    private static final int SHOWN_ISSUES = 5;
    private static final long SHUTDOWN_SECONDS = 60;
    private static final long SERVER_TASK_SECONDS = 120;
    /** Only touched on the server thread. */
    private static FabricServerSession instance;

    private final MinecraftServer server;
    private final AuditWorkspace workspace;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Match & Patch worker");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicInteger queued = new AtomicInteger();
    private volatile boolean stopping;
    // The fields below belong to the worker.
    private PersistentPackApplier applier;
    private RegistrySnapshot snapshot;
    private AuditReport report;

    private FabricServerSession(MinecraftServer server) {
        this.server = server;
        this.workspace = new AuditWorkspace(server.getWorldPath(LevelResource.ROOT));
    }

    /** Server thread only. */
    public static FabricServerSession get(MinecraftServer server) {
        if (instance == null || instance.server != server) {
            if (instance != null) instance.stopAndWait();
            instance = new FabricServerSession(server);
        }
        return instance;
    }

    /** Server thread only. Lets a running apply finish (or roll back) instead of interrupting a file write. */
    public static void shutdown(MinecraftServer server) {
        if (instance != null && instance.server == server) {
            FabricServerSession stopping = instance;
            instance = null;
            stopping.stopAndWait();
        }
    }

    private void stopAndWait() {
        stopping = true;
        worker.shutdown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SHUTDOWN_SECONDS);
        // managedBlock keeps running server tasks, so a worker waiting on the server thread can still finish.
        if (server.isSameThread()) {
            server.managedBlock(() -> worker.isTerminated() || System.nanoTime() > deadline);
        }
        if (!worker.isTerminated()) {
            LOGGER.warn("Match & Patch worker still busy at shutdown; leaving it to finish in the background");
        }
    }

    static Path gameDir() {
        return FabricLoader.getInstance().getGameDir();
    }

    static Path stateDir() {
        return gameDir().resolve(".matchpatch");
    }

    static Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

    static Path projectsDir() {
        return gameDir().resolve("matchpatch-projects");
    }

    // ---------------------------------------------------------------- entry points (server thread)

    @FunctionalInterface
    private interface Task {
        void run() throws Exception;
    }

    /** Queues work on the worker. Returns false and reports BUSY when too much is already queued. */
    private boolean submit(Task task, java.util.function.Consumer<String> onError) {
        if (queued.incrementAndGet() > MAX_QUEUED) {
            queued.decrementAndGet();
            onError.accept(BUSY);
            return false;
        }
        try {
            worker.execute(() -> {
                try {
                    if (!stopping) {
                        task.run();
                    }
                } catch (Throwable e) {
                    LOGGER.error("Match & Patch task failed", e);
                    onError.accept(describe(e));
                } finally {
                    queued.decrementAndGet();
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            queued.decrementAndGet();
            onError.accept("Match & Patch is shutting down.");
            return false;
        }
    }

    /** Called from /mp open: scans on the server thread, then analyzes, encodes and sends on the worker. */
    public void open(ServerPlayer player) {
        submit(() -> {
            scan();
            MatchPatchFabricMod.sendOpen(server, player, payload(null));
        }, message -> sendLater(player, new ActionResponse(false, message, false, null)));
    }

    /** /mp status. Console sources (RCON) need output before the command returns, so they scan inline. */
    /** Runs the headless self-test once the server has started, then stops the server. */
    void selfTest(Path out) {
        worker.execute(() -> {
            boolean ok = dev.lasu.matchpatch.core.selftest.SelfTest.run(new dev.lasu.matchpatch.core.selftest.SelfTest.Server() {
                @Override
                public OpenUiPayload open() throws IOException {
                    try {
                        scan(); return payload(null);
                    } catch (IOException | RuntimeException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new IOException(e);
                    }
                }

                @Override
                public ActionResponse handle(ActionRequest request) throws IOException {
                    return process(request);
                }

                @Override
                public RegistrySnapshot snapshot() {
                    try {
                        return onServer(() -> FabricRegistryScanner.extract(server));
                    } catch (RuntimeException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
            }, out);
            LOGGER.info("Match & Patch self-test {}; report in {}", ok ? "passed" : "failed", out);
            server.execute(() -> server.halt(false));
        });
    }

    public void status(CommandSourceStack source) {
        if (source.getEntity() == null) {
            source.sendSuccess(() -> summary(workspace.analyze(FabricRegistryScanner.extract(server)).summary()), false);
            return;
        }
        submit(() -> {
            scan();
            Component text = summary(report.summary());
            server.execute(() -> source.sendSuccess(() -> text, false));
        }, message -> server.execute(() -> source.sendFailure(Component.literal(message))));
    }

    public void audit(CommandSourceStack source, String input) {
        submit(() -> {
            scan();
            Component text = Component.literal(workspace.command(input, applier));
            server.execute(() -> source.sendSuccess(() -> text, false));
        }, message -> server.execute(() -> source.sendFailure(Component.literal(message))));
    }

    /** /mp undo and /mp reset go through the same worker as the UI, so they never race an apply. */
    public void runCommand(CommandSourceStack source, ActionType type) {
        submit(() -> {
            ActionResponse response = process(new ActionRequest(type, null, null, null, null, null));
            server.execute(() -> {
                if (response.ok()) {
                    source.sendSuccess(() -> Component.literal(response.message()), true);
                } else {
                    source.sendFailure(Component.literal(response.message()));
                }
            });
        }, message -> server.execute(() -> source.sendFailure(Component.literal(message))));
    }

    /** Called on the server thread with a complete gzip upload; decoding and the action run on the worker. */
    public void handleUpload(ServerPlayer player, byte[] gzip) {
        String name = player.getGameProfile().getName();
        submit(() -> {
            ActionResponse response;
            try {
                ActionRequest request = PayloadCodec.decodeGzip(gzip, ActionRequest.class);
                if (request == null || request.type() == null) {
                    response = new ActionResponse(false, "Invalid request: missing action type", false, null);
                } else if (!onServer(() -> !player.hasDisconnected() && player.hasPermissions(2))) {
                    // Permissions may have changed while the request waited in the queue.
                    response = new ActionResponse(false, "Match & Patch needs permission level 2.", false, null);
                } else {
                    LOGGER.info("{} requested Match & Patch action {}", name, request.type());
                    response = process(request);
                }
            } catch (Throwable e) {
                LOGGER.error("Match & Patch action from {} failed", name, e);
                response = new ActionResponse(false, "Failed: " + describe(e), false, null);
            }
            MatchPatchFabricMod.sendResponse(server, player, response);
        }, message -> sendLater(player, new ActionResponse(false, message, false, null)));
    }

    private void sendLater(ServerPlayer player, ActionResponse response) {
        MatchPatchFabricMod.sendResponse(server, player, response);
    }

    // ---------------------------------------------------------------- worker

    /** Runs a short task on the server thread and waits for it. Worker only. */
    private <T> T onServer(Supplier<T> supplier) throws Exception {
        try {
            if (stopping) {
                throw new IllegalStateException("Minecraft is stopping");
            }
            return server.submit(supplier).get(SERVER_TASK_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        } catch (TimeoutException e) {
            throw new IllegalStateException("The server thread did not answer in time");
        }
    }

    private void scan() throws Exception {
        use(onServer(() -> FabricRegistryScanner.extract(server)));
    }

    private void use(RegistrySnapshot live) throws IOException {
        snapshot = live;
        report = workspace.analyze(live);
        if (applier == null) {
            applier = FabricPackApplier.create(server, live);
        } else {
            applier.refreshSnapshot(live);
        }
    }

    private void ensureScanned() throws Exception {
        if (snapshot == null || applier == null) scan();
    }

    /** Builds the UI state from the cached scan. A non-null draft replaces the saved one. */
    private OpenUiPayload payload(DraftState draftOverride) throws IOException {
        ApplyState applyState = applier.state(snapshot);
        DraftState draft = draftOverride != null ? draftOverride : DraftStore.loadDraft(workspace.directory()).orElse(null);
        EveryCompatState everyCompat = EveryCompatConfig.read(configDir(), loaded("everycomp"));
        AlmostUnifiedState almostUnified = AlmostUnifiedConfig.read(configDir(), loaded("almostunified"), true);
        String targetId = workspace.target(applyState);
        String target = applyState.availableTargets().stream().filter(t -> t.id().equals(targetId))
                .map(t -> t.label() + " (" + t.path() + ")").findFirst().orElse(targetId);
        String format = draft != null && draft.format() != null ? draft.format()
                : applyState.format() != null ? applyState.format() : "datapack";
        return new OpenUiPayload(report, applyState, draft, everyCompat, almostUnified, loaded("kubejs"), target, format,
                UiSyncPayload.buildRecipeGrids(applier.exportSnapshot(snapshot), report, applyState.plan()), hasCompanionBackup(),
                UiSyncPayload.Diagnostics.gather(snapshot, applyState, stateDir().getParent(),
                        server.submit(() -> FabricRegistryScanner.overrides(server)).join()), revision());
    }

    private String revision() {
        return workspace.revision(applier, stateDir(), configDir());
    }

    /** Refuses a request from a screen that no longer matches the server, and tells the sender the new revision. */
    private ActionResponse process(ActionRequest request) {
        ActionResponse conflict = request.conflict(revision());
        if (conflict != null) return conflict;
        ActionResponse response;
        try {
            response = act(request);
        } catch (Exception | LinkageError e) {
            LOGGER.error("Match & Patch action {} failed", request.type(), e);
            response = new ActionResponse(false, "Failed: " + describe(e), false, null);
        }
        return request.answer(response, revision());
    }

    private ActionResponse act(ActionRequest request) throws Exception {
        switch (request.type()) {
            // These compare against or change live data, so they always start from a fresh scan.
            case APPLY, CONFIRM_APPLY, UNDO, RESET, IMPORT_PROJECT -> scan();
            default -> ensureScanned();
        }
        return switch (request.type()) {
            case APPLY, CONFIRM_APPLY -> apply(request);
            case SAVE_DRAFT -> {
                workspace.saveDraft(draft(request), applier);
                yield new ActionResponse(true, "Draft saved.", false, null);
            }
            case CLEAR_DRAFT -> {
                DraftStore.clearDraft(workspace.directory());
                yield new ActionResponse(true, "Draft cleared.", false, payload(null));
            }
            case UNDO -> {
                ApplyResult result = applier.undo();
                use(applier.refreshedSnapshot());
                yield new ActionResponse(result.ok(), ("Undid the last pack apply. " + describe(result)).strip(),
                        false, payload(null));
            }
            case UNDO_COMPANION_CONFIG -> {
                if (!hasCompanionBackup()) {
                    yield new ActionResponse(false, "No companion config changes to undo.", false, null);
                }
                yield restoreCompanions(null, null);
            }
            case RESET -> {
                ApplyResult result = applier.reset();
                use(applier.refreshedSnapshot());
                yield restoreCompanions("Removed all Match & Patch files", result);
            }
            case SAVE_COMPANION_CONFIG -> saveCompanionConfig(request);
            case EXPORT_PROJECT -> {
                Path file = DraftStore.exportProject(projectsDir(), request.projectName(), draft(request));
                yield new ActionResponse(true, "Exported " + gameDir().relativize(file), false, null);
            }
            case IMPORT_PROJECT -> importProject(request.projectName());
        };
    }

    private static boolean hasCompanionBackup() {
        return CompanionConfigBackup.available(stateDir());
    }

    /** Finishes an undo or reset. {@code done} and {@code result} are null when only companion configs had changes. */
    private ActionResponse restoreCompanions(String done, ApplyResult result) throws IOException {
        boolean ok = result == null || result.ok();
        boolean restored = false;
        String failure = null;
        try {
            restored = CompanionConfigBackup.restoreIfPresent(stateDir(), configDir(), true);
        } catch (IOException | RuntimeException e) {
            // The pack part already happened, so report both instead of failing the whole action.
            LOGGER.error("Match & Patch companion config restore failed", e);
            ok = false;
            failure = "Companion config restore failed: " + describe(e);
        }
        var message = new StringBuilder();
        if (done != null) message.append(done).append(restored ? " and restored companion configs." : ".");
        else if (restored) message.append("Restored companion configs.");
        if (restored) message.append(' ').append(restartNote());
        if (failure != null) message.append(' ').append(failure);
        if (result != null) message.append(' ').append(describe(result));
        return new ActionResponse(ok, message.toString().strip(), restored, payload(null));
    }

    private String restartNote() {
        return "Restart Minecraft to take effect." + (server.isDedicatedServer()
                ? " Dedicated server: copy the changed files in config/ to every client, or they cannot join." : "");
    }

    private ActionResponse apply(ActionRequest request) throws Exception {
        DraftState requested = draft(request);
        PatchPlan plan = requested.plan();
        boolean hasPlan = plan != null && !isEmpty(plan);
        boolean companions = !isEmpty(requested.everyCompatEdits()) || !isEmpty(requested.almostUnifiedEdits());
        ApplyState state = applier.state(snapshot);
        if (!hasPlan && !companions && state.plan() == null) {
            return new ActionResponse(false, "Nothing staged to apply.", false, null);
        }
        var message = new StringBuilder();
        boolean ok = true;
        if (plan != null && (hasPlan || state.plan() != null)) {
            // An empty plan while fixes are active means "remove them"; an identical plan is a no-op.
            PatchPlan target = plan;
            List<String> collisions = collisionWarnings(target);
            if (!collisions.isEmpty() && request.type() != ActionType.CONFIRM_APPLY) {
                return new ActionResponse(true, "New recipe collisions: " + limit(collisions)
                        + ". Review before choosing Apply anyway.", false, null, true);
            }
            workspace.saveDraft(requested, applier);
            ApplyResult result = applier.apply(requested.format(),
                    "datapack".equals(requested.format()) ? workspace.target(state) : null, target);
            if (result.unchanged()) {
                message.append(result.message()).append('.');
            } else {
                use(applier.refreshedSnapshot());
                message.append("Applied ").append(result.writtenFiles().size()).append(" files as ")
                        .append(requested.format()).append(" and reloaded.");
            }
            ok = result.ok();
            String details = describe(result);
            if (!details.isEmpty()) message.append(' ').append(details);
            if (!collisions.isEmpty()) {
                message.append(" Collision warnings: ").append(limit(collisions)).append('.');
            }
        }
        boolean restart = false;
        if (companions) {
            try {
                message.append(' ').append(writeCompanionConfigs(requested));
                restart = true;
            } catch (Exception e) {
                LOGGER.error("Match & Patch companion config write failed", e);
                message.append(hasPlan ? " Pack applied, but the companion config write failed: "
                        : " Companion config write failed: ").append(describe(e));
                // Keep the unsaved companion edits staged on the client.
                return new ActionResponse(false, message.toString().strip(), false,
                        payload(new DraftState(null, requested.everyCompatEdits(), requested.almostUnifiedEdits(),
                                requested.format(), System.currentTimeMillis())));
            }
        }
        DraftStore.clearDraft(workspace.directory());
        return new ActionResponse(ok, message.toString().strip(), restart, payload(null));
    }

    private List<String> collisionWarnings(PatchPlan plan) {
        List<RecipeCollisionFinding> findings = PlanCollisionChecker.check(applier.exportSnapshot(snapshot), plan);
        return findings.stream().map(c -> c.recipeA() + " vs " + c.recipeB()
                + (c.conflictingInput() == null ? "" : " on " + c.conflictingInput())).toList();
    }

    private ActionResponse saveCompanionConfig(ActionRequest request) throws Exception {
        DraftState requested = draft(request);
        String message = writeCompanionConfigs(requested);
        var saved = DraftStore.loadDraft(workspace.directory());
        if (saved.isPresent()) {
            // Those edits are on disk now, so the draft must not stage them again.
            DraftState old = saved.get();
            DraftStore.saveDraft(workspace.directory(), new DraftState(old.plan(),
                    isEmpty(requested.everyCompatEdits()) ? old.everyCompatEdits() : null,
                    isEmpty(requested.almostUnifiedEdits()) ? old.almostUnifiedEdits() : null,
                    old.format(), old.savedAtEpochMs(), old.base()));
        }
        return new ActionResponse(true, message, true, payload(null));
    }

    private ActionResponse importProject(String requestedName) throws Exception {
        String name = DraftStore.sanitizeName(requestedName);
        Path file = projectsDir().resolve(name + DraftStore.PROJECT_SUFFIX);
        if (!Files.isRegularFile(file)) {
            List<String> projects = DraftStore.listProjects(projectsDir());
            return new ActionResponse(false, "No project named " + name + ". "
                    + (projects.isEmpty() ? "There are no exported projects." : "Available: " + String.join(", ", projects)),
                    false, null);
        }
        DraftState project;
        try {
            project = DraftStore.importProject(file);
            if (project == null) throw new IllegalArgumentException("empty file");
            validate(project.plan());
            validateFormat(project.format());
        } catch (RuntimeException e) {
            return new ActionResponse(false, "Cannot import " + name + ": " + describe(e), false, null);
        }
        var warnings = new ArrayList<String>();
        if (project.plan() != null) {
            var items = new java.util.HashSet<>(snapshot.items().stream().map(item -> item.id()).toList());
            var missing = new java.util.LinkedHashSet<String>();
            project.plan().tagAdditions().forEach(add -> add.items().stream()
                    .filter(id -> !id.startsWith("#") && !items.contains(id)).forEach(missing::add));
            project.plan().customConversions().forEach(c -> {
                if (!items.contains(c.inputItem())) missing.add(c.inputItem());
                if (!items.contains(c.outputItem())) missing.add(c.outputItem());
            });
            if (!missing.isEmpty()) warnings.add("Items not installed here: " + limit(List.copyOf(missing)));
        }
        workspace.saveDraft(project, applier);
        String message = "Imported " + name + " as the current draft."
                + (warnings.isEmpty() ? "" : " Warning: " + String.join("; ", warnings) + ".");
        return new ActionResponse(true, message, false, payload(null));
    }

    private String writeCompanionConfigs(DraftState requested) throws IOException {
        EveryCompatEdits ec = requested.everyCompatEdits();
        AlmostUnifiedEdits au = requested.almostUnifiedEdits();
        // Check everything first: a rejected request must not replace the undo snapshot.
        if (isEmpty(ec) && isEmpty(au)) throw new IllegalArgumentException("No companion config edits staged.");
        if (!isEmpty(ec) && !loaded("everycomp")) throw new IllegalArgumentException("Every Compat is not installed.");
        if (!isEmpty(au)) {
            AlmostUnifiedState state = AlmostUnifiedConfig.read(configDir(), loaded("almostunified"), true);
            if (!state.installed()) throw new IllegalArgumentException("Almost Unified is not installed.");
            if (!state.fileExists()) {
                throw new IllegalArgumentException("Run game once to generate almostunified/unification/materials.json");
            }
        }
        CompanionConfigBackup.apply(stateDir(), configDir(), true, ec, au);
        var message = new StringBuilder();
        if (!isEmpty(ec)) {
            message.append("Updated Every Compat config. ");
        }
        if (!isEmpty(au)) {
            message.append("Updated Almost Unified config. ");
        }
        return message.append(restartNote()).toString();
    }

    private DraftState draft(ActionRequest request) {
        validate(request.plan());
        String format = request.format() == null ? "datapack" : request.format();
        validateFormat(format);
        return new DraftState(request.plan(), request.everyCompatEdits(), request.almostUnifiedEdits(), format,
                System.currentTimeMillis());
    }

    private static void validateFormat(String format) {
        if (format == null) return;
        if (!"datapack".equals(format) && !"kubejs".equals(format)) {
            throw new IllegalArgumentException("Unknown format " + format);
        }
        if ("kubejs".equals(format) && !loaded("kubejs")) {
            throw new IllegalArgumentException("KubeJS is not installed, so the KubeJS format is unavailable.");
        }
    }

    private static void validate(PatchPlan plan) {
        if (plan == null) return;
        if (!"1.21.1".equals(plan.mcVersion()) || !"fabric".equals(plan.loader())) {
            throw new IllegalArgumentException("This plan is for " + plan.loader() + " " + plan.mcVersion()
                    + ", not Fabric 1.21.1");
        }
        if (plan.tagAdditions() == null || plan.recipeRewrites() == null || plan.customConversions() == null
                || plan.recipeRemovals() == null) {
            throw new IllegalArgumentException("The plan is missing sections");
        }
        plan.tagAdditions().forEach(addition -> {
            requireId(addition.tag(), true);
            if (addition.items() == null) throw new IllegalArgumentException("Tag " + addition.tag() + " has no items");
            addition.items().forEach(item -> requireId(item, true));
        });
        plan.recipeRewrites().forEach(rewrite -> {
            requireId(rewrite.recipeId(), false);
            if (rewrite.fromItem() != null) {
                requireId(rewrite.fromItem(), true);
            }
            if (rewrite.hasInput()) {
                requireId(rewrite.replacement(), true);
            }
            Integer slot = rewrite.slotIndex();
            if (slot != null && (slot < 0 || slot >= 9)) {
                throw new IllegalArgumentException("Invalid recipe slot " + slot);
            }
            Integer count = rewrite.outputCountOverride();
            if (count != null && (count < 1 || count > 64)) {
                throw new IllegalArgumentException("Invalid recipe output count " + count);
            }
            if (!rewrite.hasInput() && count == null) {
                throw new IllegalArgumentException("Recipe rewrite has no changes");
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

    private static boolean loaded(String mod) {
        return FabricLoader.getInstance().isModLoaded(mod);
    }

    private static boolean isEmpty(PatchPlan plan) {
        return plan.tagAdditions().isEmpty() && plan.recipeRewrites().isEmpty()
                && plan.customConversions().isEmpty() && plan.recipeRemovals().isEmpty();
    }

    private static boolean isEmpty(EveryCompatEdits edits) {
        return edits == null || edits.isEmpty();
    }

    private static boolean isEmpty(AlmostUnifiedEdits edits) {
        return edits == null || edits.isEmpty();
    }

    private static String limit(List<String> issues) {
        String shown = String.join("; ", issues.subList(0, Math.min(SHOWN_ISSUES, issues.size())));
        return issues.size() > SHOWN_ISSUES ? shown + "; and " + (issues.size() - SHOWN_ISSUES) + " more in the server log" : shown;
    }

    /** Verification counts plus every warning or edit Minecraft did not keep. */
    private static String describe(ApplyResult result) {
        var text = new StringBuilder();
        var issues = new ArrayList<>(result.warnings());
        ApplyVerification check = result.verification();
        if (check != null) {
            var counts = new ArrayList<String>();
            count(counts, check.tagAdditions(), "tag additions");
            count(counts, check.recipeRewrites(), "rewrites");
            count(counts, check.recipeRemovals(), "removals");
            count(counts, check.conversions(), "conversions");
            if (!counts.isEmpty()) text.append("Confirmed ").append(String.join(", ", counts)).append('.');
            issues.addAll(check.unconfirmed());
        }
        if (!issues.isEmpty()) {
            issues.forEach(issue -> LOGGER.warn("Match & Patch apply: {}", issue));
            text.append(" Issues: ").append(limit(issues)).append('.');
        }
        return text.toString().strip();
    }

    private static void count(List<String> output, ApplyVerification.Count count, String label) {
        if (count.requested() > 0) output.add(count.confirmed() + "/" + count.requested() + " " + label);
    }

    private static String describe(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null) {
            error = error.getCause();
        }
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private static Component summary(Summary summary) {
        return Component.literal(
                "Match & Patch: scanned %d mods, %d items, and %d recipes.\n".formatted(
                        summary.modsScanned(), summary.itemsScanned(), summary.recipesScanned())
                + "%d untagged items, %d hardcoded recipes, %d duplicate groups, %d wood gaps, %d collisions, %d broken tags.\n"
                        .formatted(summary.untaggedCount(), summary.hardcodedRecipeCount(),
                                summary.duplicateGroupCount(), summary.woodGapCount(),
                                summary.collisionCount(), summary.brokenTagCount())
                + "Health score %d/100.".formatted(summary.healthScore()));
    }
}
