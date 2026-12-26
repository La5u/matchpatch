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
import java.util.ArrayList;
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
    void verifiesAddedDuplicateAgainstOriginalOnApplyReopenRetryAndUndo() throws Exception {
        var cod = new IngredientRef("item", "minecraft:cod", 1);
        var source = new RecipeInfo("example:stew", "example", "minecraft:crafting_shapeless", "example:stew", 1,
                List.of(cod), """
                {"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:cod"}],"result":{"item":"example:stew"}}
                """);
        var before = snapshot(false, source);
        var live = new AtomicReference<>(before);
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), before, pack -> live.get());
        var append = new PatchPlan.RecipeRewrite(source.id(), null, "item:minecraft:cod", null, 8);
        var plan = plan(List.of(), List.of(append), List.of());
        var failure = assertThrows(IllegalStateException.class, () -> applier.apply("datapack", plan));
        assertTrue(failure.getMessage().contains("slot 9"));
        assertFalse(Files.exists(game.resolve(PACK + RECIPE)));
        assertNull(applier.state(before).plan());

        String json = source.rawJson().replace("}]", "},{\"item\":\"minecraft:cod\"}]");
        var changed = snapshot(false, new RecipeInfo(source.id(), source.modId(), source.type(), source.resultItem(), 1,
                List.of(new IngredientRef("item", "minecraft:cod", 2)), json));
        live.set(changed);
        assertEquals(1, applier.apply("datapack", plan).verification().recipeRewrites().confirmed());
        var reopened = new PersistentPackApplier(game, game.resolve(WORLD), changed, pack -> live.get());
        assertTrue(reopened.apply("datapack", plan).unchanged());

        // A script can change the live list without changing the generated JSON on disk.
        var stale = snapshot(false, new RecipeInfo(source.id(), source.modId(), source.type(), source.resultItem(), 1,
                List.of(cod), json));
        reopened.refreshSnapshot(stale);
        assertTrue(reopened.apply("datapack", plan).reloaded());
        var empty = plan(List.of(), List.of(), List.of());
        live.set(before);
        reopened.apply("datapack", empty);
        assertThrows(IllegalStateException.class, reopened::undo);
        assertFalse(Files.exists(game.resolve(PACK + RECIPE)));
        assertTrue(reopened.state(before).canUndo());
        live.set(changed);
        assertEquals(1, reopened.undo().verification().recipeRewrites().confirmed());
        assertTrue(Files.exists(game.resolve(PACK + RECIPE)));
    }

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
        var stateJson = JsonParser.parseString(Files.readString(game.resolve("world/.matchpatch/state.json"))).getAsJsonObject();
        assertEquals("world", stateJson.get("target").getAsString());
        assertEquals("datapack", stateJson.get("format").getAsString());
        assertEquals(4, stateJson.getAsJsonArray("writtenFiles").size());
        assertEquals(1, stateJson.getAsJsonObject("previousPlan").getAsJsonArray("recipeRewrites").size());

        reopened.undo();
        assertEquals(a, reopened.state(live.get()).plan());
        assertFalse(Files.exists(game.resolve(PACK + "data/example/recipes/obsolete.json")));
        assertTrue(reopened.state(live.get()).canUndo());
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
    void undoesEveryApplyOneByOneAfterAReopen() throws Exception {
        var source = recipe("item", "minecraft:cod", 1);
        var fish = List.of("minecraft:cod", "example:item0", "example:item1", "example:item2", "example:item3", "example:item4");
        var live = new AtomicReference<>(snapshot(false, fish, source));
        PersistentPackApplier.Reload reload = pack -> live.get();
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), live.get(), reload);
        var plans = new ArrayList<PatchPlan>();
        var contents = new ArrayList<String>();
        for (int i = 1; i <= 5; i++) {
            var items = new ArrayList<String>();
            for (int n = 0; n < i; n++) items.add("example:item" + n);
            plans.add(plan(List.of(new PatchPlan.TagAddition("forge:fish", items)), List.of(), List.of()));
            applier.apply("datapack", plans.get(i - 1));
            contents.add(Files.readString(game.resolve(PACK + TAG)));
        }
        var reopened = new PersistentPackApplier(game, game.resolve(WORLD), live.get(), reload);
        for (int i = 3; i >= 0; i--) {
            assertTrue(reopened.undo().warnings().isEmpty());
            assertEquals(plans.get(i), reopened.state(live.get()).plan());
            assertEquals(contents.get(i), Files.readString(game.resolve(PACK + TAG)));
        }
        assertTrue(reopened.state(live.get()).canUndo());
        reopened.undo();
        assertNull(reopened.state(live.get()).plan());
        assertFalse(Files.exists(game.resolve(PACK + TAG)));
        assertFalse(reopened.state(live.get()).canUndo());
        assertThrows(IllegalArgumentException.class, reopened::undo);
    }

    private static PatchPlan fishPlan(int items) {
        var ids = new ArrayList<String>();
        for (int i = 0; i < items; i++) ids.add("example:item" + i);
        return plan(List.of(new PatchPlan.TagAddition("forge:fish", ids)), List.of(), List.of());
    }

    private static final List<String> FISH = List.of("minecraft:cod", "example:item0", "example:item1", "example:item2");

    @Test
    void undoInACopiedWorldNeverInstallsTheOtherWorldsPatches() throws Exception {
        var live = snapshot(false, FISH);
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), live, pack -> live);
        for (int i = 1; i <= 3; i++) applier.apply("datapack", "world", fishPlan(i));
        Path state = game.resolve("copy/.matchpatch/state.json");
        Files.createDirectories(state.getParent());
        Files.copy(game.resolve("world/.matchpatch/state.json"), state);
        var copy = new PersistentPackApplier(game, game.resolve("copy/datapacks"), live, pack -> live);
        for (int i = 0; i < 5 && copy.state(live).canUndo(); i++) {
            copy.undo();
            assertNull(copy.state(live).plan());
            assertFalse(Files.exists(game.resolve("copy/datapacks/matchpatch_generated/" + TAG)));
        }
        assertFalse(copy.state(live).canUndo());
        assertEquals(fishPlan(3), applier.state(live).plan());
    }

    @Test
    void undoGoesBackThroughAnApplyThatRemovedEveryFix() throws Exception {
        for (boolean oldState : List.of(false, true)) {
            String world = oldState ? "old/datapacks" : WORLD;
            var live = snapshot(false, FISH);
            var applier = new PersistentPackApplier(game, game.resolve(world), live, pack -> live);
            for (int items : List.of(1, 0, 2, 3)) {
                applier.apply("datapack", "world", items == 0 ? plan(List.of(), List.of(), List.of()) : fishPlan(items));
            }
            Path state = game.resolve(world).resolveSibling(".matchpatch/state.json");
            if (oldState) {
                String json = Files.readString(state);
                String stripped = json.replaceAll(",\\s*\"world\": *\"[^\"]*matchpatch_generated\"", "");
                assertNotEquals(json, stripped);
                Files.writeString(state, stripped);
            }
            applier = new PersistentPackApplier(game, game.resolve(world), live, pack -> live);
            applier.undo();
            assertEquals(fishPlan(2), applier.state(live).plan());
            applier.undo();
            assertFalse(Files.exists(game.resolve(world).resolve("matchpatch_generated/" + TAG)));
            applier.undo();
            assertEquals(fishPlan(1), applier.state(live).plan());
            applier.undo();
            assertNull(applier.state(live).plan());
            assertFalse(applier.state(live).canUndo());
        }
    }

    @Test
    void undoRefusesToTakeOverAnotherWorldsHistory() throws Exception {
        Files.createDirectories(game.resolve("config/paxi/datapacks"));
        var live = snapshot(false, FISH);
        var a = new PersistentPackApplier(game, game.resolve(WORLD), live, pack -> live);
        a.apply("datapack", "world", fishPlan(1));
        a.apply("datapack", "world", fishPlan(2));
        a.apply("datapack", "config/paxi/datapacks", fishPlan(3));
        a.apply("datapack", "config/paxi/datapacks", fishPlan(1));
        var b = new PersistentPackApplier(game, game.resolve("other/datapacks"), live, pack -> live);
        b.undo();
        assertEquals(fishPlan(3), b.state(live).plan());
        assertTrue(assertThrows(IllegalArgumentException.class, b::undo).getMessage().contains("another world"));
        assertEquals(fishPlan(3), b.state(live).plan());
        a = new PersistentPackApplier(game, game.resolve(WORLD), live, pack -> live);
        a.undo();
        assertEquals(fishPlan(2), a.state(live).plan());
        a.undo();
        assertEquals(fishPlan(1), a.state(live).plan());
    }

    @Test
    void anUndoStepThatNoLongerFitsIsKeptUntilItFitsAgain() throws Exception {
        var live = new AtomicReference<>(snapshot(true, FISH));
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), live.get(), pack -> live.get());
        applier.apply("kubejs", fishPlan(1));
        applier.apply("datapack", "world", fishPlan(2));
        applier.apply("datapack", "world", fishPlan(3));
        live.set(snapshot(false, FISH));
        applier.refreshSnapshot(live.get());
        applier.undo();
        assertEquals(fishPlan(2), applier.state(live.get()).plan());
        String history = applier.history();
        var failure = assertThrows(IllegalArgumentException.class, applier::undo);
        assertTrue(failure.getMessage().startsWith("The previous patch no longer fits"), failure.getMessage());
        assertEquals(fishPlan(2), applier.state(live.get()).plan());
        assertEquals(history, applier.history());
        live.set(snapshot(true, FISH));
        applier.refreshSnapshot(live.get());
        applier.undo();
        assertEquals(fishPlan(1), applier.state(live.get()).plan());
        applier.apply("datapack", "world", fishPlan(2));
        applier.undo();
        assertEquals(fishPlan(1), applier.state(live.get()).plan());
        applier.undo();
        assertNull(applier.state(live.get()).plan());
        assertFalse(applier.state(live.get()).canUndo());
    }

    @Test
    void appliesThroughASymlinkedGameDirectoryButRefusesLinksInsideIt() throws Exception {
        Path real = Files.createDirectories(game.resolve("real"));
        Path link = Files.createSymbolicLink(game.resolve("link"), real);
        Path datapacks = Files.createDirectories(link.resolve(WORLD));
        var source = recipe("item", "minecraft:cod", 1);
        var before = snapshot(false, source);
        var live = new AtomicReference<>(snapshot(false, recipe("tag", "forge:fish", 2)));
        var packs = new java.util.ArrayList<Path>();
        var applier = new PersistentPackApplier(link, datapacks, before, pack -> {
            packs.add(pack);
            return live.get();
        });
        var plan = plan(List.of(), List.of(new PatchPlan.RecipeRewrite(source.id(), "minecraft:cod", "forge:fish", 2)), List.of());
        assertTrue(applier.apply("datapack", plan).ok());
        assertTrue(Files.exists(real.resolve(PACK + RECIPE)));
        assertTrue(PersistentPackApplier.isWorldPack(packs.get(0), datapacks));
        live.set(before);
        applier.undo();
        assertFalse(Files.exists(real.resolve(PACK + RECIPE)));

        Path outside = Files.createDirectories(game.resolve("outside"));
        Files.createSymbolicLink(real.resolve("linked"), outside);
        var linked = Files.createDirectories(link.resolve("linked/datapacks"));
        assertThrows(Exception.class, () -> new PersistentPackApplier(link, linked, before, pack -> live.get())
                .apply("datapack", plan));
        assertFalse(Files.exists(outside.resolve("datapacks/" + PersistentPackApplier.PACK_NAME)));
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

    @Test
    void eachWorldKeepsItsOwnStateAndResetNeverTouchesAnotherWorld() throws Exception {
        var live = snapshot(false);
        var plan = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod"))), List.of(), List.of());
        var worldA = new PersistentPackApplier(game, game.resolve("saves/A/datapacks"), live, pack -> live);
        worldA.apply("datapack", "world", plan);
        Path packA = game.resolve("saves/A/datapacks/matchpatch_generated/" + TAG);
        assertTrue(Files.exists(packA));
        assertTrue(Files.exists(game.resolve("saves/A/.matchpatch/state.json")));
        assertFalse(Files.exists(game.resolve(".matchpatch/state.json")));

        var worldB = new PersistentPackApplier(game, game.resolve("saves/B/datapacks"), live, pack -> live);
        assertNull(worldB.state(live).plan());
        worldB.apply("datapack", "world", plan);
        worldB.reset();
        assertFalse(Files.exists(game.resolve("saves/B/datapacks/matchpatch_generated/" + TAG)));
        assertTrue(Files.exists(packA));
        assertEquals(plan, new PersistentPackApplier(game, game.resolve("saves/A/datapacks"), live, pack -> live)
                .state(live).plan());
    }

    @Test
    void legacyInstanceStateIsAdoptedOnlyByItsOwnWorld() throws Exception {
        var live = snapshot(false);
        var plan = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod"))), List.of(), List.of());
        new PersistentPackApplier(game, game.resolve("saves/A/datapacks"), live, pack -> live).apply("datapack", "world", plan);
        Path legacy = game.resolve(".matchpatch/state.json");
        Files.createDirectories(legacy.getParent());
        Files.move(game.resolve("saves/A/.matchpatch/state.json"), legacy);

        var worldB = new PersistentPackApplier(game, game.resolve("saves/B/datapacks"), live, pack -> live);
        assertNull(worldB.state(live).plan());
        assertTrue(Files.exists(legacy));
        var worldA = new PersistentPackApplier(game, game.resolve("saves/A/datapacks"), live, pack -> live);
        assertEquals(plan, worldA.state(live).plan());
        assertFalse(Files.exists(legacy));
        assertTrue(Files.exists(game.resolve("saves/A/.matchpatch/state.json")));
        worldA.reset();
        assertFalse(Files.exists(game.resolve("saves/A/datapacks/matchpatch_generated/" + TAG)));
    }

    @Test
    void failedVerificationRestoresFilesAndCanRetryTheSamePlan() throws Exception {
        var before = snapshot(false);
        var live = new AtomicReference<>(before);
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), before, pack -> live.get());
        var plan = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:salmon"))),
                List.of(), List.of());

        var failure = assertThrows(IllegalStateException.class, () -> applier.apply("datapack", plan));
        assertTrue(failure.getMessage().contains("did not gain minecraft:salmon"));
        assertFalse(Files.exists(game.resolve(PACK + TAG)));
        assertNull(applier.state(before).plan());
        assertFalse(applier.state(before).canUndo());

        live.set(snapshot(false, List.of("minecraft:cod", "minecraft:salmon")));
        assertTrue(applier.apply("datapack", plan).reloaded());
        assertEquals(plan, applier.state(before).plan());
    }

    @Test
    void migratesGlobalManifestAcrossWorldsAndUndoLeavesOtherWorldsUntouched() throws Exception {
        var live = snapshot(true);
        var plan = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod"))), List.of(), List.of());
        Path worldA = game.resolve("saves/A/datapacks");
        var first = new PersistentPackApplier(game, worldA, live, pack -> live);
        first.apply("datapack", plan);
        first.apply("kubejs", plan);
        Path global = game.resolve(".matchpatch/global-state.json");
        Path old = worldA.getParent().resolve(".matchpatch/state.json");
        Files.move(global, old); // Simulate the old world-local ownership of the global script.

        var second = new PersistentPackApplier(game, game.resolve("saves/B/datapacks"), live, pack -> live);
        assertEquals(plan, second.state(live).plan());
        assertEquals("kubejs", second.state(live).format());
        assertTrue(second.apply("kubejs", plan).unchanged());
        assertTrue(Files.exists(global));
        assertFalse(Files.exists(old));
        assertThrows(IllegalArgumentException.class, second::undo);
        assertEquals(plan, second.state(live).plan());
        second.reset();
        assertNull(second.state(live).plan());
        assertFalse(Files.exists(game.resolve("kubejs/server_scripts/matchpatch_generated.js")));
        assertFalse(Files.exists(worldA.resolve("matchpatch_generated")));
    }

    @Test
    void reapplyingAnUnchangedPlanKeepsTheUndoTargetAndSkipsReload() throws Exception {
        var live = snapshot(false);
        var reloads = new AtomicInteger();
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), live, pack -> {
            reloads.incrementAndGet();
            try {
                String text = Files.readString(pack.resolve(TAG));
                return snapshot(false, text.contains("minecraft:salmon") ? List.of("minecraft:cod", "minecraft:salmon")
                        : List.of("minecraft:cod"));
            } catch (java.io.IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        var a = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod"))), List.of(), List.of());
        var b = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod", "minecraft:salmon"))),
                List.of(), List.of());
        applier.apply("datapack", "world", a);
        applier.apply("datapack", "world", b);
        var again = applier.apply("datapack", "world", b);
        assertTrue(again.ok());
        assertTrue(again.unchanged());
        assertFalse(again.reloaded());
        assertEquals(ApplyResult.NO_CHANGES, again.message());
        assertEquals(2, reloads.get());
        var empty = new PersistentPackApplier(game, game.resolve("other/datapacks"), live, pack -> live);
        assertTrue(empty.apply("datapack", "world", plan(List.of(), List.of(), List.of())).unchanged());

        applier.undo();
        assertEquals(a, applier.state(live).plan());
        assertFalse(Files.readString(game.resolve(PACK + TAG)).contains("salmon"));
    }

    @Test
    void reapplyRestoresDeletedOrEditedManagedFilesInsteadOfReportingNoOp() throws Exception {
        var live = snapshot(false);
        var reloads = new AtomicInteger();
        var applier = new PersistentPackApplier(game, game.resolve(WORLD), live, pack -> {
            reloads.incrementAndGet();
            if (pack == null) return live;
            try {
                String text = Files.readString(pack.resolve(TAG));
                return snapshot(false, text.contains("minecraft:salmon") ? List.of("minecraft:cod", "minecraft:salmon")
                        : List.of("minecraft:cod"));
            } catch (java.io.IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        var a = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod"))), List.of(), List.of());
        var b = plan(List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod", "minecraft:salmon"))),
                List.of(), List.of());
        applier.apply("datapack", "world", a);
        applier.apply("datapack", "world", b);
        Path tag = game.resolve(PACK + TAG);
        String expected = Files.readString(tag);
        Files.delete(tag);

        var restored = applier.apply("datapack", "world", b);
        assertFalse(restored.unchanged());
        assertTrue(restored.reloaded());
        assertEquals(expected, Files.readString(tag));
        assertEquals(3, reloads.get());

        Files.writeString(tag, "tampered");
        assertFalse(applier.apply("datapack", "world", b).unchanged());
        assertEquals(expected, Files.readString(tag));
        assertTrue(applier.apply("datapack", "world", b).unchanged());

        assertEquals(List.of("tampered"), editedCopies());
        Files.writeString(tag, "mine");
        applier.undo();
        assertEquals(a, applier.state(live).plan());
        assertTrue(editedCopies().contains("mine"));
        Files.writeString(tag, "mine again");
        assertTrue(applier.reset().warnings().get(0).contains("world/.matchpatch/edited/"));
        assertFalse(Files.exists(tag));
        assertEquals(3, editedCopies().size());
    }

    private List<String> editedCopies() throws Exception {
        try (var files = Files.walk(game.resolve("world/.matchpatch/edited"))) {
            var texts = new java.util.ArrayList<String>();
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) texts.add(Files.readString(file));
            return texts;
        }
    }

    private static RegistrySnapshot snapshot(boolean kubejs, RecipeInfo... recipes) {
        return snapshot(kubejs, List.of("minecraft:cod"), recipes);
    }

    private static RegistrySnapshot snapshot(boolean kubejs, List<String> fish, RecipeInfo... recipes) {
        return new RegistrySnapshot("1.20.1", "forge", "forge", "",
                kubejs ? List.of(new ModInfo("kubejs", "KubeJS", "6")) : List.of(), List.of(),
                Map.of("forge:fish", fish), List.of(recipes));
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
