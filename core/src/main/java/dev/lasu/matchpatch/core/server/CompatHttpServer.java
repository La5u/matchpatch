package dev.lasu.matchpatch.core.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.GapAnalyzer;
import dev.lasu.matchpatch.core.analyze.PlanCollisionChecker;
import dev.lasu.matchpatch.core.analyze.Summary;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.KubeJSExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

public final class CompatHttpServer implements AutoCloseable {
    public static final int PREFERRED_PORT = 18472;

    private static final String ICON_ROUTE = "/api/icon/";
    private static final String WEB_ROOT = "/assets/matchpatch/web/";
    private static final int MAX_REQUEST_BYTES = 4 * 1024 * 1024;
    private static final Gson JSON = new GsonBuilder()
            .serializeNulls()
            .create();

    private record View(RegistrySnapshot snapshot, AuditReport audit) {}

    private volatile View view;
    private final PackApplier applier;
    private final Function<String, byte[]> iconProvider;
    private final ReentrantLock applyLock = new ReentrantLock();
    private final HttpServer server;
    private final ExecutorService executor;
    private boolean started;
    private boolean closed;

    public CompatHttpServer(RegistrySnapshot snapshot, PackApplier applier) throws IOException {
        this(snapshot, applier, PREFERRED_PORT);
    }

    public CompatHttpServer(RegistrySnapshot snapshot, PackApplier applier, int preferredPort)
            throws IOException {
        this(snapshot, applier, preferredPort, null);
    }

    public CompatHttpServer(RegistrySnapshot snapshot, PackApplier applier,
                            Function<String, byte[]> iconProvider) throws IOException {
        this(snapshot, applier, PREFERRED_PORT, iconProvider);
    }

    public CompatHttpServer(RegistrySnapshot snapshot, PackApplier applier, int preferredPort,
                            Function<String, byte[]> iconProvider) throws IOException {
        this.view = new View(Objects.requireNonNull(snapshot, "snapshot"), GapAnalyzer.analyze(snapshot));
        this.applier = applier;
        this.iconProvider = iconProvider;
        this.server = bind(preferredPort);
        this.executor = Executors.newFixedThreadPool(4);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    public synchronized int start() {
        if (closed) {
            throw new IllegalStateException("Server has been closed");
        }
        if (!started) {
            server.start();
            started = true;
        }
        return getPort();
    }

    public int getPort() {
        return server.getAddress().getPort();
    }

    public void refresh(Supplier<RegistrySnapshot> scan) {
        // The Minecraft thread must stay available to finish an in-progress HTTP reload.
        if (!applyLock.tryLock()) return;
        try {
            RegistrySnapshot snapshot = scan.get();
            if (applier != null) applier.refreshSnapshot(snapshot);
            view = new View(snapshot, GapAnalyzer.analyze(snapshot));
        } finally {
            applyLock.unlock();
        }
    }

    public Summary summary() {
        return view.audit().summary();
    }

    public String sshTunnelHint() {
        int port = getPort();
        return "SSH tunnel: ssh -L " + port + ":127.0.0.1:" + port + " <server>";
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            server.stop(0);
            executor.shutdown();
        }
    }

    private static HttpServer bind(int port) throws IOException {
        try {
            return HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        } catch (BindException e) {
            if (port == 0) {
                throw e;
            }
            return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith(ICON_ROUTE)) {
                serveIcon(exchange, path.substring(ICON_ROUTE.length()));
            } else if (path.equals("/api") || path.startsWith("/api/")) {
                handleApi(exchange, path);
            } else {
                serveStatic(exchange, path);
            }
        } catch (RequestTooLarge e) {
            error(exchange, 413, "Request body is too large");
        } catch (JsonParseException | IllegalArgumentException e) {
            error(exchange, 400, e.getMessage() == null ? "Invalid request" : e.getMessage());
        } finally {
            exchange.close();
        }
    }

    private void serveIcon(HttpExchange exchange, String assetPath) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod())) {
            methodNotAllowed(exchange, "GET");
            return;
        }
        int slash = assetPath.indexOf('/');
        String itemId = slash < 0 || assetPath.indexOf(':') >= 0 ? ""
                : assetPath.substring(0, slash) + ":" + assetPath.substring(slash + 1);
        byte[] png = iconProvider != null && JarIconExtractor.isResourceId(itemId)
                ? iconProvider.apply(itemId) : null;
        if (png == null || png.length == 0) {
            error(exchange, 404, "Icon not found");
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "image/png");
        exchange.getResponseHeaders().set("Cache-Control", "public, max-age=3600");
        exchange.sendResponseHeaders(200, png.length);
        exchange.getResponseBody().write(png);
    }

    private void handleApi(HttpExchange exchange, String path) throws IOException {
        String method = switch (path) {
            case "/api/health", "/api/snapshot", "/api/audit", "/api/state" -> "GET";
            case "/api/preview/datapack", "/api/preview/kubejs", "/api/check-plan",
                    "/api/apply", "/api/undo", "/api/reset" -> "POST";
            default -> null;
        };
        if (method == null) {
            error(exchange, 404, "Unknown API endpoint");
            return;
        }
        if (!method.equals(exchange.getRequestMethod())) {
            methodNotAllowed(exchange, method);
            return;
        }

        View current = view;
        RegistrySnapshot snapshot = current.snapshot();
        switch (path) {
            case "/api/health" -> sendJson(exchange, 200, Map.of(
                    "status", "ok", "mcVersion", snapshot.mcVersion(),
                    "loader", snapshot.loader(), "canApply", applier != null,
                    "kubejsInstalled", snapshot.kubejsInstalled(), "availableTargets", state(snapshot).availableTargets()));
            case "/api/state" -> sendJson(exchange, 200, state(snapshot));
            case "/api/snapshot" -> sendJson(exchange, 200, snapshot);
            case "/api/audit" -> sendJson(exchange, 200, current.audit());
            case "/api/preview/datapack", "/api/preview/kubejs" -> {
                PatchPlan plan = readJson(exchange, PatchPlan.class);
                checkVersion(snapshot, plan);
                RegistrySnapshot source = applier == null ? snapshot : applier.exportSnapshot(snapshot);
                var files = path.endsWith("/datapack") ? DatapackExporter.export(source, plan)
                        : KubeJSExporter.export(source, plan);
                sendJson(exchange, 200, Map.of("files", files,
                        "warnings", DatapackExporter.rewriteWarnings(source, plan)));
            }
            case "/api/check-plan" -> {
                PatchPlan plan = readJson(exchange, PatchPlan.class);
                RegistrySnapshot source = applier == null ? snapshot : applier.exportSnapshot(snapshot);
                sendJson(exchange, 200, Map.of("newCollisions",
                        PlanCollisionChecker.check(source, plan, current.audit().recipeCollisions())));
            }
            case "/api/apply", "/api/undo", "/api/reset" -> mutate(exchange, path);
        }
    }

    private ApplyState state(RegistrySnapshot snapshot) {
        return applier == null ? new ApplyState(null, false, null, null, snapshot.kubejsInstalled(), java.util.List.of())
                : applier.state(snapshot);
    }

    private void mutate(HttpExchange exchange, String path) throws IOException {
        if (applier == null) {
            error(exchange, 503, "Pack application is unavailable");
            return;
        }
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && !origin.equals("http://127.0.0.1:" + getPort())
                && !origin.equals("http://localhost:" + getPort())) {
            error(exchange, 403, "Pack application requires a local origin");
            return;
        }
        ApplyResult result;
        ApplyRequest request = path.endsWith("/apply") ? readJson(exchange, ApplyRequest.class) : null;
        applyLock.lock();
        try {
            if (request != null) {
                if (!"datapack".equals(request.format()) && !"kubejs".equals(request.format())) {
                    throw new IllegalArgumentException("Expected format datapack or kubejs");
                }
                RegistrySnapshot snapshot = view.snapshot();
                checkVersion(snapshot, request.plan());
                if ("kubejs".equals(request.format()) && !snapshot.kubejsInstalled()) {
                    throw new IllegalArgumentException("Install KubeJS to apply this format, or choose Datapack.");
                }
                result = applier.apply(request.format(), request.target(), request.plan());
            } else {
                result = path.endsWith("/undo") ? applier.undo() : applier.reset();
            }
            RegistrySnapshot refreshed = applier.refreshedSnapshot();
            if (refreshed != null) {
                view = new View(refreshed, GapAnalyzer.analyze(refreshed));
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            System.getLogger(CompatHttpServer.class.getName()).log(
                    System.Logger.Level.ERROR, "Failed to apply Match & Patch patch", e);
            error(exchange, 500, e.getMessage() == null ? "Pack application failed. Check the server log." : e.getMessage());
            return;
        } finally {
            applyLock.unlock();
        }
        sendJson(exchange, 200, result);
    }

    private static void checkVersion(RegistrySnapshot snapshot, PatchPlan plan) {
        if (plan == null) {
            throw new IllegalArgumentException("Expected a patch plan");
        }
        if (!snapshot.mcVersion().equals(plan.mcVersion())) {
            throw new IllegalArgumentException("The patch plan targets a different Minecraft version");
        }
    }

    private static <T> T readJson(HttpExchange exchange, Class<T> type) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
        if (bytes.length > MAX_REQUEST_BYTES) {
            throw new RequestTooLarge();
        }
        T result;
        try {
            result = JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), type);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid JSON request body", e);
        }
        if (result == null) {
            throw new IllegalArgumentException("Expected a JSON request body");
        }
        return result;
    }

    private static void serveStatic(HttpExchange exchange, String path) throws IOException {
        boolean head = exchange.getRequestMethod().equals("HEAD");
        if (!head && !exchange.getRequestMethod().equals("GET")) {
            methodNotAllowed(exchange, "GET, HEAD");
            return;
        }

        String resource = path.substring(1);
        if (resource.indexOf('\\') >= 0 || resource.indexOf('\0') >= 0
                || Arrays.asList(resource.split("/")).contains("..")) {
            error(exchange, 404, "Resource not found");
            return;
        }

        if (!resource.isEmpty() && !resource.endsWith("/") && sendResource(exchange, resource, head)) {
            return;
        }
        String lastSegment = resource.substring(resource.lastIndexOf('/') + 1);
        if (!resource.startsWith("assets/") && !lastSegment.contains(".")
                && sendResource(exchange, "index.html", head)) {
            return;
        }
        error(exchange, 404, "Resource not found");
    }

    private static boolean sendResource(HttpExchange exchange, String resource, boolean head)
            throws IOException {
        try (InputStream input = CompatHttpServer.class.getResourceAsStream(WEB_ROOT + resource)) {
            if (input == null) {
                return false;
            }
            byte[] data = input.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", contentType(resource));
            if (head) {
                exchange.getResponseHeaders().set("Content-Length", Integer.toString(data.length));
                exchange.sendResponseHeaders(200, -1);
            } else {
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
            return true;
        }
    }

    private static String contentType(String resource) {
        return switch (resource.substring(resource.lastIndexOf('.') + 1)) {
            case "html" -> "text/html; charset=utf-8";
            case "js", "mjs" -> "text/javascript; charset=utf-8";
            case "css" -> "text/css; charset=utf-8";
            case "json", "map" -> "application/json; charset=utf-8";
            case "svg" -> "image/svg+xml";
            case "png" -> "image/png";
            case "ico" -> "image/x-icon";
            case "woff" -> "font/woff";
            case "woff2" -> "font/woff2";
            default -> "application/octet-stream";
        };
    }

    private static void methodNotAllowed(HttpExchange exchange, String allowed) throws IOException {
        exchange.getResponseHeaders().set("Allow", allowed);
        error(exchange, 405, "Method not allowed");
    }

    private static void error(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, Map.of("error", message));
    }

    private static void sendJson(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = JSON.toJson(value).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        if ("HEAD".equals(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private record ApplyRequest(String format, String target, PatchPlan plan) {}

    private static final class RequestTooLarge extends IOException {}
}
