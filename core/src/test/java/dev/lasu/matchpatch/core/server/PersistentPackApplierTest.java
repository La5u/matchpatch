package dev.lasu.matchpatch.core.server;

import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PersistentPackApplierTest {
    @TempDir Path game;
    private static final String WORLD = "world/datapacks";
    private static final String PACK = WORLD + "/matchpatch_generated/";
    private static final String RECIPE = "data/example/recipes/stew.json";
    private static final String TAG = "data/forge/tags/items/fish.json";

    @Test
    void persistsAdditivePlansAndOriginalRecipesAcrossReopenAndDeletesOnlyStaleFiles() throws Exception {
        var source = recipe("item", "minecraft:cod", 1);
        var fixed = recipe("tag", "forge:fish", 2);
        var live = new AtomicReference<>(snapshot(false, source));
        var reloads = new AtomicInteger();
        PersistentPackApplier.Reload reload = pack -> {
            reloads.incrementAndGet();
            return live.get();
        };
        var first = new PersistentPackApplier(game, game.resolve(WORLD), live.get(), reload);
        var rewrite = new PatchPlan.RecipeRewrite(source.id(), "minecraft:cod", "forge:fish", 2);
        var addition = new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod"));
        var a = plan(List.of(addition), List.of(rewrite), List.of());
        live.set(snapshot(false, fixed));
        var applied = first.apply("datapack", "world", a);
        assertEquals(new ApplyVerification.Count(1, 1), applied.verification().recipeRewrites());
        assertTrue(Files.exists(game.resolve(PACK + TAG)));
        assertTrue(Files.exists(game.resolve(PACK + RECIPE)));
        Path unrelated = Files.writeString(game.resolve(PACK + "README.txt"), "keep");

        var reopened = new PersistentPackApplier(game, game.resolve(WORLD), live.get(), reload);
        assertEquals(a, reopened.state(live.get()).plan());
        assertTrue(reopened.state(live.get()).canUndo());
        var b = plan(List.of(addition), List.of(rewrite), List.of("example:obsolete"));
        reopened.apply("datapack", "world", b);
        assertTrue(Files.exists(game.resolve(PACK + RECIPE)));
        assertTrue(Files.exists(game.resolve(PACK + "data/example/recipes/obsolete.json")));
        var stateJson = JsonParser.parseString(Files.readString(game.resolve(".matchpatch/state.json"))).getAsJsonObject();
        assertEquals("world", stateJson.get("target").getAsString());
        assertEquals("datapack", stateJson.get("format").getAsString());
        assertEquals(4, stateJson.getAsJsonArray("writtenFiles").size());
        assertEquals(1, stateJson.getAsJsonObject("previousPlan").getAsJsonArray("recipeRewrites").size());

        reopened.undo();
        assertEquals(a, reopened.state(live.get()).plan());
        assertFalse(Files.exists(game.resolve(PACK + "data/example/recipes/obsolete.json")));
        assertFalse(reopened.state(live.get()).canUndo());
        live.set(snapshot(false, source));
        reopened.apply("datapack", "world", plan(List.of(addition), List.of(), List.of()));
        assertFalse(Files.exists(game.resolve(PACK + RECIPE)));
        reopened.apply("datapack", "world", plan(List.of(), List.of(), List.of()));
        assertFalse(Files.exists(game.resolve(PACK + TAG)));
        assertFalse(Files.exists(game.resolve(PACK + "pack.mcmeta")));
        reopened.undo();
        assertTrue(Files.exists(game.resolve(PACK + TAG)));
        reopened.reset();
        assertNull(reopened.state(live.get()).plan());
        assertFalse(reopened.state(live.get()).canUndo());
        assertFalse(Files.exists(game.resolve(PACK + TAG)));
        assertEquals("keep", Files.readString(unrelated));
        assertEquals(7, reloads.get());
    }

    @Test
    void discoversTargetsAndMovesBetweenWorldGlobalAndKubeJs() throws Exception {
        Files.createDirectories(game.resolve("config/paxi/datapacks"));
        Files.createDirectories(game.resolve("config/openloader/data"));
        Files.createDirectories(game.resolve("global_packs/required_data"));
        var live = snapshot(true, recipe("item", "minecraft:cod", 1));
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), live, pack -> live);
        assertEquals(List.of("world", "config/paxi/datapacks", "config/openloader/data", "global_packs/required_data", "kubejs/data"),
                applier.state(live).availableTargets().stream().map(ApplyState.Target::id).toList());
        var plan = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod"))), List.of(), List.of());
        applier.apply("datapack", "world", plan);
        applier.apply("datapack", "config/paxi/datapacks", plan);
        assertFalse(Files.exists(game.resolve(PACK + TAG)));
        Path global = game.resolve("config/paxi/datapacks/matchpatch_generated/" + TAG);
        assertTrue(Files.exists(global));
        applier.apply("kubejs", "kubejs/data", plan);
        assertFalse(Files.exists(global));
        assertTrue(Files.exists(game.resolve("kubejs/server_scripts/matchpatch_generated.js")));
        applier.undo();
        assertTrue(Files.exists(global));
        assertFalse(Files.exists(game.resolve("kubejs/server_scripts/matchpatch_generated.js")));
    }

    @Test
    void failedReloadRollsBackFilesAndHistoryAndNeverOverwritesAnUnmanagedFile() throws Exception {
        var snapshot = snapshot(true);
        var fail = new AtomicInteger();
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), snapshot, pack -> {
            if (fail.getAndDecrement() == 1) throw new IllegalStateException("test reload failed");
            return snapshot;
        });
        var a = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod"))), List.of(), List.of());
        applier.apply("datapack", "world", a);
        fail.set(1);
        assertThrows(IllegalStateException.class, applier::reset);
        assertEquals(a, applier.state(snapshot).plan());
        assertTrue(Files.exists(game.resolve(PACK + TAG)));
        var foreign = game.resolve("kubejs/data/forge/tags/items/fish.json");
        Files.createDirectories(foreign.getParent());
        Files.writeString(foreign, "owner data");
        assertThrows(UncheckedIOException.class, () -> applier.apply("datapack", "kubejs/data", a));
        assertEquals("owner data", Files.readString(foreign));
        assertTrue(Files.exists(game.resolve(PACK + TAG)));
    }

    @Test
    void neverAdvertisesOrWritesKubeJsJustBecauseTheFolderExists() throws Exception {
        Files.createDirectories(game.resolve("kubejs/data"));
        var snapshot = snapshot(false);
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), snapshot, pack -> fail("Should not reload"));
        assertFalse(applier.state(snapshot).kubejsInstalled());
        assertEquals(List.of("world"), applier.state(snapshot).availableTargets().stream().map(ApplyState.Target::id).toList());
        assertThrows(IllegalArgumentException.class, () -> applier.apply("kubejs", plan(List.of(), List.of(), List.of())));
    }

    private static RegistrySnapshot snapshot(boolean kubejs, RecipeInfo... recipes) {
        return new RegistrySnapshot("1.20.1", "forge", "forge", "",
                kubejs ? List.of(new ModInfo("kubejs", "KubeJS", "6")) : List.of(), List.of(),
                Map.of("forge:fish", List.of("minecraft:cod")), List.of(recipes));
    }

    private static RecipeInfo recipe(String kind, String ingredient, int count) {
        return new RecipeInfo("example:stew", "example", "example:machine", "example:stew", count,
                List.of(new IngredientRef(kind, ingredient, 1)),
                """
                {"type":"example:machine","input":{"%s":"%s"},"result":{"item":"example:stew","count":%d}}
                """.formatted(kind, ingredient, count));
    }

    private static PatchPlan plan(List<PatchPlan.TagAddition> tags, List<PatchPlan.RecipeRewrite> rewrites, List<String> removals) {
        return new PatchPlan("1.20.1", "forge", "test", tags, rewrites, List.of(), removals);
    }
}
