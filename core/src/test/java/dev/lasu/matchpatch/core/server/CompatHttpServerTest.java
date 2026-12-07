package dev.lasu.matchpatch.core.server;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.export.KubeJSExporter;
import dev.lasu.matchpatch.core.model.DemoSnapshotFactory;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class CompatHttpServerTest {
    private static final String PLAN = """
            {
              "mcVersion": "1.20.1",
              "loader": "forge",
              "packName": "matchpatch_generated",
              "tagAdditions": [{"tag": "forge:raw_fishes", "items": ["aquaculture:atlantic_cod"]}],
              "recipeRewrites": [],
              "customConversions": []
            }
            """;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    private final AtomicReference<String> applied = new AtomicReference<>();
    private CompatHttpServer server;
    private int port;

    @BeforeEach
    void start() throws IOException {
        server = new CompatHttpServer(DemoSnapshotFactory.create(), (format, plan) -> {
            applied.set(format + "/" + plan.packName());
            return new ApplyResult(true, List.of("pack.mcmeta"), true);
        }, 0);
        port = server.start();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void servesHealthSnapshotAndAudit() throws Exception {
        JsonObject health = json(get("/api/health"), 200);
        assertEquals("ok", health.get("status").getAsString());
        assertEquals("1.20.1", health.get("mcVersion").getAsString());
        assertEquals("forge", health.get("loader").getAsString());
        assertTrue(health.get("canApply").getAsBoolean());

        JsonObject snapshot = json(get("/api/snapshot"), 200);
        assertEquals("forge", snapshot.get("tagNamespace").getAsString());
        assertTrue(snapshot.getAsJsonArray("items").size() > 0);
        assertTrue(snapshot.getAsJsonObject("tags").has("forge:raw_fishes"));

        JsonObject audit = json(get("/api/audit"), 200);
        assertEquals(snapshot.getAsJsonArray("items").size(),
                audit.getAsJsonObject("summary").get("itemsScanned").getAsInt());
        assertTrue(audit.getAsJsonArray("untaggedLookalikes").size() > 0);
        assertTrue(audit.getAsJsonObject("woodMatrix").has("coverage"));
    }

    @Test
    void previewsBothFormatsAndInvokesApplyCallback() throws Exception {
        JsonObject files = json(post("/api/preview/datapack", PLAN), 200).getAsJsonObject("files");
        assertTrue(files.has("pack.mcmeta"));
        assertTrue(files.get("data/forge/tags/items/raw_fishes.json").getAsString()
                .contains("aquaculture:atlantic_cod"));

        JsonObject script = json(post("/api/preview/kubejs", PLAN), 200);
        assertEquals(KubeJSExporter.FILENAME, script.get("filename").getAsString());
        assertTrue(script.get("content").getAsString().contains("forge:raw_fishes"));
        assertNull(applied.get());

        JsonObject result = json(post("/api/apply", "{\"format\":\"datapack\",\"plan\":" + PLAN + "}"), 200);
        assertTrue(result.get("ok").getAsBoolean());
        assertTrue(result.get("reloaded").getAsBoolean());
        assertEquals("pack.mcmeta", result.getAsJsonArray("writtenFiles").get(0).getAsString());
        assertEquals("datapack/matchpatch_generated", applied.get());
    }

    @Test
    void checksForNewPlanCollisionsWithoutApplyingThePlan() throws Exception {
        var snapshot = new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), List.of(),
                Map.of("forge:fruits", List.of("test:pear")),
                List.of(fruitRecipe("a", "tag", "forge:fruits"), fruitRecipe("b", "item", "test:apple"),
                        fruitRecipe("c", "tag", "forge:fruits")));
        try (var checker = new CompatHttpServer(snapshot, null, 0)) {
            port = checker.start();
            String plan = """
                    {"mcVersion":"1.20.1","loader":"forge",
                     "tagAdditions":[{"tag":"forge:fruits","items":["test:apple"]}]}
                    """;
            var findings = json(post("/api/check-plan", plan), 200).getAsJsonArray("newCollisions");
            assertEquals(2, findings.size());
            assertEquals("collision:test:a|test:b", findings.get(0).getAsJsonObject().get("id").getAsString());
            assertEquals("test:b", findings.get(0).getAsJsonObject().get("recipeB").getAsString());
            assertEquals("collision:test:b|test:c", findings.get(1).getAsJsonObject().get("id").getAsString());

            String resolved = plan.replace("\"tagAdditions\"", "\"recipeRemovals\":[\"test:b\"],\"tagAdditions\"");
            assertTrue(json(post("/api/check-plan", resolved), 200).getAsJsonArray("newCollisions").isEmpty());
            assertEquals(1, json(get("/api/audit"), 200).getAsJsonArray("recipeCollisions").size());
            assertNull(applied.get());
        }
    }

    private static RecipeInfo fruitRecipe(String name, String selector, String value) {
        return new RecipeInfo("test:" + name, "test", "minecraft:crafting_shapeless", "test:result_" + name, 1,
                List.of(), """
                {"type":"minecraft:crafting_shapeless","ingredients":[{"%s":"%s"}]}
                """.formatted(selector, value));
    }

    @Test
    void servesAssetsAndFallsBackForClientRoutes() throws Exception {
        HttpResponse<String> index = get("/");
        assertEquals(200, index.statusCode());
        assertTrue(index.headers().firstValue("Content-Type").orElseThrow().startsWith("text/html"));
        assertTrue(index.body().contains("Match &amp; Patch fixture"));
        assertEquals(index.body(), get("/audit/wood?sort=name").body());

        HttpResponse<String> js = get("/assets/app.js");
        assertEquals(200, js.statusCode());
        assertTrue(js.headers().firstValue("Content-Type").orElseThrow().startsWith("text/javascript"));
        assertTrue(js.body().contains("export const appName"));
        assertEquals(404, get("/assets/missing.js").statusCode());

        HttpResponse<String> head = send(request("/").method("HEAD", HttpRequest.BodyPublishers.noBody()).build());
        assertEquals(200, head.statusCode());
        assertEquals("", head.body());
    }

    @Test
    void rejectsUnknownEndpointsMethodsAndMalformedRequests() throws Exception {
        json(get("/api/missing"), 404);
        HttpResponse<String> response = get("/api/preview/datapack");
        json(response, 405);
        assertEquals("POST", response.headers().firstValue("Allow").orElseThrow());
        json(post("/api/preview/kubejs", "{"), 400);
        HttpResponse<String> check = get("/api/check-plan");
        json(check, 405);
        assertEquals("POST", check.headers().firstValue("Allow").orElseThrow());
        json(post("/api/check-plan", "{"), 400);
        json(post("/api/check-plan", "null"), 400);
        json(post("/api/check-plan", "{\"tagAdditions\":[{}]}"), 400);
        json(post("/api/preview/datapack", "null"), 400);
        json(post("/api/preview/kubejs", "{\"tagAdditions\":[null]}"), 400);
        json(post("/api/apply", "{\"format\":\"zip\",\"plan\":" + PLAN + "}"), 400);
        json(post("/api/apply", "{\"format\":\"datapack\"}"), 400);
        json(post("/api/apply", "{\"format\":\"kubejs\",\"plan\":{}}"), 400);
        assertNull(applied.get());
    }

    @Test
    void acceptsApplyFromTheBundledUiAndRejectsCrossOriginApply() throws Exception {
        String body = "{\"format\":\"kubejs\",\"plan\":" + PLAN + "}";
        json(send(request("/api/apply").header("Origin", "https://example.test")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build()), 403);
        assertNull(applied.get());
        json(send(request("/api/apply").header("Origin", "http://127.0.0.1:" + port)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build()), 200);
        assertEquals("kubejs/matchpatch_generated", applied.get());
    }

    @Test
    void fallsBackFromOccupiedPortAndSupportsReadOnlyMode() throws Exception {
        try (ServerSocket occupied = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"));
             CompatHttpServer readOnly = new CompatHttpServer(
                     DemoSnapshotFactory.create("1.21.1"), null, occupied.getLocalPort())) {
            port = readOnly.start();
            assertNotEquals(occupied.getLocalPort(), port);
            JsonObject health = json(get("/api/health"), 200);
            assertFalse(health.get("canApply").getAsBoolean());
            assertEquals("neoforge", health.get("loader").getAsString());
            json(post("/api/apply", "{\"format\":\"datapack\",\"plan\":" + PLAN + "}"), 503);
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send(request(path).GET().build());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return send(request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> response, int status) {
        assertEquals(status, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/json"));
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
}
