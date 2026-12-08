package dev.lasu.matchpatch.neoforge;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.GapAnalyzer;
import dev.lasu.matchpatch.core.config.AlmostUnifiedConfig;
import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.AlmostUnifiedState;
import dev.lasu.matchpatch.core.config.EveryCompatConfig;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.config.EveryCompatState;
import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.draft.DraftStore;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.server.ApplyResult;
import dev.lasu.matchpatch.core.server.ApplyState;
import dev.lasu.matchpatch.core.server.PersistentPackApplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One per running server. Heavy actions run on a worker so reloads can use the server thread. */
public final class NeoForgeSessionService {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static NeoForgeSessionService instance;

    private final MinecraftServer server;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Match & Patch worker");
        thread.setDaemon(true);
        return thread;
    });
    private PersistentPackApplier applier;

    private NeoForgeSessionService(MinecraftServer server) {
        this.server = server;
    }

    public static synchronized NeoForgeSessionService get(MinecraftServer server) {
        if (instance == null || instance.server != server) {
            if (instance != null) instance.close();
            instance = new NeoForgeSessionService(server);
        }
        return instance;
    }

    public static synchronized void shutdown() {
        if (instance != null) {
            instance.close();
            instance = null;
        }
    }

    private void close() {
        worker.shutdownNow();
    }

    static Path gameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    static Path stateDir() {
        return gameDir().resolve(".matchpatch");
    }

    static Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    static Path projectsDir() {
        return gameDir().resolve("matchpatch-projects");
    }

    /** Must run on the server thread. */
    public RegistrySnapshot scan() {
        return NeoForgeRegistryExtractor.extract(server);
    }

    /** Must run on the server thread. */
    public PersistentPackApplier applierFor(RegistrySnapshot snapshot) throws IOException {
        return applier(snapshot);
    }

    private synchronized PersistentPackApplier applier(RegistrySnapshot snapshot) throws IOException {
        if (applier == null) {
            applier = NeoForgePackApplier.create(server, snapshot);
        } else {
            applier.refreshSnapshot(snapshot);
        }
        return applier;
    }

    /** Must run on the server thread. */
    public OpenUiPayload buildPayload(RegistrySnapshot snapshot) throws IOException {
        AuditReport report = GapAnalyzer.analyze(snapshot);
        ApplyState applyState = applier(snapshot).state(snapshot);
        DraftState draft = DraftStore.loadDraft(stateDir()).orElse(null);
        EveryCompatState everyCompat = EveryCompatConfig.read(configDir(), ModList.get().isLoaded("everycomp"));
        AlmostUnifiedState almostUnified = AlmostUnifiedConfig.read(configDir(), ModList.get().isLoaded("almostunified"));
        boolean kubeJs = ModList.get().isLoaded("kubejs");
        String target = applyState.activeTarget() == null ? "This World"
                : applyState.availableTargets().stream().filter(t -> t.id().equals(applyState.activeTarget()))
                .map(t -> t.label() + " (" + t.path() + ")").findFirst().orElse(applyState.activeTarget());
        String format = draft != null ? draft.format() : applyState.format() != null ? applyState.format() : "datapack";
        return new OpenUiPayload(report, applyState, draft, everyCompat, almostUnified, kubeJs, target, format,
                UiSyncPayload.buildRecipeGrids(snapshot, report));
    }

    /** Called from /mp open on the server thread. */
    public void open(ServerPlayer player) throws IOException {
        NeoForgeNetwork.sendOpen(player, buildPayload(scan()));
    }

    /** Called on the server thread from the network handler. */
    public void handle(ServerPlayer player, ActionRequest request) {
        UUID id = player.getUUID();
        worker.execute(() -> {
            ActionResponse response;
            try {
                response = process(request);
            } catch (Exception e) {
                LOGGER.error("Match & Patch action {} failed", request.type(), e);
                response = new ActionResponse(false, "Failed: " + e.getMessage(), false, null);
            }
            ActionResponse result = response;
            server.execute(() -> {
                ServerPlayer target = server.getPlayerList().getPlayer(id);
                if (target != null) NeoForgeNetwork.sendResponse(target, result);
            });
        });
    }

    private OpenUiPayload refreshed() {
        return onServer(() -> buildPayload(scan()));
    }

    private OpenUiPayload refreshed(RegistrySnapshot snapshot) {
        return onServer(() -> buildPayload(snapshot));
    }

    private interface IoSupplier<T> {
        T get() throws IOException;
    }

    private <T> T onServer(IoSupplier<T> supplier) {
        return server.submit(() -> {
            try {
                return supplier.get();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }).join();
    }

    private ActionResponse process(ActionRequest request) throws IOException {
        if (request.type() == null) {
            return new ActionResponse(false, "Missing action type", false, null);
        }
        String format = request.format() == null ? "datapack" : request.format();
        return switch (request.type()) {
            case APPLY -> apply(request, format);
            case SAVE_DRAFT -> {
                DraftStore.saveDraft(stateDir(), draftOf(request, format));
                yield new ActionResponse(true, "Draft saved.", false, refreshed());
            }
            case CLEAR_DRAFT -> {
                DraftStore.clearDraft(stateDir());
                yield new ActionResponse(true, "Draft cleared.", false, refreshed());
            }
            case UNDO -> {
                ApplyResult result = applierOnServer().undo();
                yield new ActionResponse(result.ok(), "Undid the last apply." + warnings(result), false,
                        refreshed(applier.refreshedSnapshot()));
            }
            case RESET -> {
                ApplyResult result = applierOnServer().reset();
                yield new ActionResponse(result.ok(), "Removed all Match & Patch files." + warnings(result), false,
                        refreshed(applier.refreshedSnapshot()));
            }
            case SAVE_COMPANION_CONFIG -> {
                String message = writeCompanionConfigs(request);
                yield new ActionResponse(true, message, true, refreshed());
            }
            case EXPORT_PROJECT -> {
                Path file = DraftStore.exportProject(projectsDir(), request.projectName(), draftOf(request, format));
                yield new ActionResponse(true, "Exported " + gameDir().relativize(file), false, null);
            }
            case IMPORT_PROJECT -> {
                Path file = projectsDir().resolve(DraftStore.sanitizeName(request.projectName()) + DraftStore.PROJECT_SUFFIX);
                if (!Files.isRegularFile(file)) {
                    yield new ActionResponse(false, "No project named " + DraftStore.sanitizeName(request.projectName()), false, null);
                }
                DraftStore.saveDraft(stateDir(), DraftStore.importProject(file));
                yield new ActionResponse(true, "Imported project " + file.getFileName() + " as the current draft.", false,
                        refreshed());
            }
        };
    }

    private PersistentPackApplier applierOnServer() {
        return onServer(() -> applier(scan()));
    }

    private ActionResponse apply(ActionRequest request, String format) throws IOException {
        PatchPlan plan = request.plan();
        boolean hasPlan = plan != null && (!plan.tagAdditions().isEmpty() || !plan.recipeRewrites().isEmpty()
                || !plan.customConversions().isEmpty() || !plan.recipeRemovals().isEmpty());
        boolean hasConfig = !isEmpty(request.everyCompatEdits()) || !isEmpty(request.almostUnifiedEdits());
        if (!hasPlan && !hasConfig) {
            return new ActionResponse(false, "Nothing staged to apply.", false, null);
        }
        var message = new StringBuilder();
        RegistrySnapshot live = null;
        if (hasPlan) {
            ApplyResult result = applierOnServer().apply(format, plan);
            live = applier.refreshedSnapshot();
            message.append("Applied ").append(result.writtenFiles().size()).append(" files as ").append(format)
                    .append(" and reloaded.").append(warnings(result));
        }
        boolean restart = false;
        if (hasConfig) {
            if (message.length() > 0) message.append(' ');
            message.append(writeCompanionConfigs(request));
            restart = true;
        }
        DraftStore.clearDraft(stateDir());
        return new ActionResponse(true, message.toString(), restart, live == null ? refreshed() : refreshed(live));
    }

    private String writeCompanionConfigs(ActionRequest request) throws IOException {
        var message = new StringBuilder();
        EveryCompatEdits ec = request.everyCompatEdits();
        if (!isEmpty(ec)) {
            if (!ModList.get().isLoaded("everycomp")) {
                throw new IllegalArgumentException("Every Compat is not installed.");
            }
            EveryCompatConfig.applyEdits(configDir(), ec);
            message.append("Updated Every Compat config. ");
        }
        AlmostUnifiedEdits au = request.almostUnifiedEdits();
        if (!isEmpty(au)) {
            AlmostUnifiedState state = AlmostUnifiedConfig.read(configDir(), ModList.get().isLoaded("almostunified"));
            if (!state.installed()) {
                throw new IllegalArgumentException("Almost Unified is not installed.");
            }
            if (!state.fileExists()) {
                throw new IllegalArgumentException("Run game once to generate almostunified/unification/materials.json");
            }
            AlmostUnifiedConfig.applyEdits(configDir(), au);
            message.append("Updated Almost Unified config. ");
        }
        if (message.isEmpty()) {
            throw new IllegalArgumentException("No companion config edits staged.");
        }
        return message.append("Restart Minecraft to take effect.").toString();
    }

    private static DraftState draftOf(ActionRequest request, String format) {
        return new DraftState(request.plan(), request.everyCompatEdits(), request.almostUnifiedEdits(), format,
                System.currentTimeMillis());
    }

    private static boolean isEmpty(EveryCompatEdits edits) {
        return edits == null || edits.isEmpty();
    }

    private static boolean isEmpty(AlmostUnifiedEdits edits) {
        return edits == null || edits.isEmpty();
    }

    private static String warnings(ApplyResult result) {
        return result.warnings().isEmpty() ? "" : " Warnings: " + String.join("; ", result.warnings());
    }
}
