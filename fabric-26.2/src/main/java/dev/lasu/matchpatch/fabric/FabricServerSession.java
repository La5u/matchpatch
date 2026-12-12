package dev.lasu.matchpatch.fabric;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.GapAnalyzer;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

/**
 * Per-server read-only diagnostic worker for Fabric 26.2.
 * Heavy analysis runs on a single daemon worker thread so commands do not stall the server tick thread.
 * No world files, datapacks, or companion configs are written.
 */
public final class FabricServerSession {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String BUSY = "Match & Patch is busy with earlier requests. Try again in a moment.";
    private static final int MAX_QUEUED = 4;
    private static final long SHUTDOWN_SECONDS = 15;
    private static final long SERVER_TASK_SECONDS = 60;

    /** Server thread only. */
    private static FabricServerSession instance;

    private final MinecraftServer server;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Match & Patch 26.2 worker");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicInteger queued = new AtomicInteger();
    private volatile boolean stopping;

    private final Object cacheLock = new Object();
    private long reloadGeneration;
    private CachedScan cache;

    private record CachedScan(
            RegistrySnapshot snapshot,
            AuditReport report,
            Map<String, List<String>> overrides,
            long scanMs,
            long generation) {}

    @FunctionalInterface
    private interface DiagnosticAction {
        String run(CachedScan scan, boolean fresh);
    }

    private FabricServerSession(MinecraftServer server) {
        this.server = server;
    }

    /** Server thread only. */
    public static FabricServerSession get(MinecraftServer server) {
        if (instance == null || instance.server != server) {
            if (instance != null) {
                instance.stopAndWait();
            }
            instance = new FabricServerSession(server);
        }
        return instance;
    }

    /** Server thread only. */
    public static void invalidateCache(MinecraftServer server) {
        if (instance != null && instance.server == server) {
            instance.invalidate();
        }
    }

    /** Server thread only. */
    public static void shutdown(MinecraftServer server) {
        if (instance != null && instance.server == server) {
            FabricServerSession current = instance;
            instance = null;
            current.stopAndWait();
        }
    }

    private void invalidate() {
        synchronized (cacheLock) {
            reloadGeneration++;
            cache = null;
        }
    }

    private void stopAndWait() {
        stopping = true;
        worker.shutdown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SHUTDOWN_SECONDS);
        if (server.isSameThread()) {
            server.managedBlock(() -> worker.isTerminated() || System.nanoTime() > deadline);
        }
        if (!worker.isTerminated()) {
            LOGGER.warn("Match & Patch 26.2 worker still running at shutdown");
        }
    }

    public void status(CommandSourceStack source, boolean forceScan) {
        runDiagnostic(source, forceScan, (scan, fresh) ->
                ReadOnlyDiagnostics.status(scan.snapshot(), scan.report(), scan.scanMs(), fresh));
    }

    public void diagnose(CommandSourceStack source, String target) {
        runDiagnostic(source, false, (scan, fresh) ->
                ReadOnlyDiagnostics.diagnose(scan.snapshot(), scan.report(), scan.overrides(), target));
    }

    public void trace(CommandSourceStack source, String target) {
        runDiagnostic(source, false, (scan, fresh) ->
                ReadOnlyDiagnostics.trace(scan.snapshot(), target));
    }

    public void sources(CommandSourceStack source) {
        runDiagnostic(source, false, (scan, fresh) ->
                ReadOnlyDiagnostics.sources(scan.snapshot()));
    }

    public void matrix(CommandSourceStack source, String args) {
        runDiagnostic(source, false, (scan, fresh) ->
                ReadOnlyDiagnostics.matrix(scan.snapshot(), args));
    }

    public void conflicts(CommandSourceStack source, String filter) {
        runDiagnostic(source, false, (scan, fresh) ->
                ReadOnlyDiagnostics.conflicts(scan.report(), filter));
    }

    private void runDiagnostic(CommandSourceStack source, boolean forceScan, DiagnosticAction action) {
        if (queued.incrementAndGet() > MAX_QUEUED) {
            queued.decrementAndGet();
            source.sendFailure(Component.literal(BUSY));
            return;
        }
        try {
            worker.execute(() -> {
                try {
                    if (stopping) {
                        return;
                    }
                    CachedScan current;
                    synchronized (cacheLock) {
                        current = (cache != null && cache.generation() == reloadGeneration) ? cache : null;
                    }
                    boolean scannedNow = false;
                    if (forceScan || current == null) {
                        current = scan();
                        scannedNow = true;
                    }
                    String text = ReadOnlyDiagnostics.capResponse(action.run(current, scannedNow));
                    server.execute(() -> source.sendSuccess(() -> Component.literal(text), false));
                } catch (Throwable error) {
                    LOGGER.warn("Match & Patch diagnostic failed", error);
                    String message = ReadOnlyDiagnostics.capResponse(describe(error));
                    server.execute(() -> source.sendFailure(Component.literal(message)));
                } finally {
                    queued.decrementAndGet();
                }
            });
        } catch (RejectedExecutionException e) {
            queued.decrementAndGet();
            source.sendFailure(Component.literal("Match & Patch is shutting down."));
        }
    }

    private CachedScan scan() throws Exception {
        long start = System.nanoTime();
        record CapturedScan(FabricRegistryScanner.ScanData data, long generation) {}
        CapturedScan captured = onServer(() -> {
            long gen;
            synchronized (cacheLock) {
                gen = reloadGeneration;
            }
            return new CapturedScan(FabricRegistryScanner.scan(server), gen);
        });
        AuditReport analyzed = GapAnalyzer.analyze(captured.data().snapshot());
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        CachedScan fresh = new CachedScan(
                captured.data().snapshot(),
                analyzed,
                captured.data().overrides(),
                elapsedMs,
                captured.generation());
        synchronized (cacheLock) {
            if (reloadGeneration == captured.generation()) {
                cache = fresh;
            }
        }
        return fresh;
    }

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

    private static String describe(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null) {
            error = error.getCause();
        }
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
}
