package dev.lasu.matchpatch.core.server;

import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.draft.DraftStore;
import dev.lasu.matchpatch.core.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AuditWorkspaceTest {
    @TempDir Path game;

    private RegistrySnapshot pack(String version, List<String> members, boolean recipe) {
        var soup = new RecipeInfo("a:soup", "a", "a:custom", "a:soup", 1,
                List.of(new IngredientRef("tag", "a:missing", 1)), null);
        return new RegistrySnapshot("1.20.1", "forge", "forge", "today",
                List.of(new ModInfo("a", "A", version)), List.of(), Map.of("a:fruit", members),
                recipe ? List.of(soup) : List.of());
    }

    private PersistentPackApplier applier(AuditWorkspace workspace, RegistrySnapshot snapshot) throws Exception {
        return new PersistentPackApplier(game, workspace.directory().getParent().resolve("datapacks"),
                snapshot, ignored -> snapshot);
    }

    @Test void diagnosticsUseTheSavedDraftWithoutApplyingOrReloading() throws Exception {
        var ws = new AuditWorkspace(game.resolve("A"));
        var live = pack("1", List.of(), true);
        var app = new PersistentPackApplier(game, game.resolve("A/datapacks"), live, path -> {
            throw new AssertionError("Unexpected reload");
        });
        assertThrows(IllegalArgumentException.class, () -> ws.command("simulate", app));
        var plan = new dev.lasu.matchpatch.core.export.PatchPlan("1.20.1", "forge", "test",
                List.of(), List.of(), List.of(), List.of("a:soup"));
        DraftStore.saveDraft(ws.directory(), new DraftState(plan, null, null, "datapack", 5));
        ws.command("simulate", app);
        assertTrue(Files.readString(ws.directory().resolve("simulation.md")).contains("a:soup"));
        ws.command("trace a:soup", app);
        ws.command("matrix", app);
        ws.command("sources", app);
        assertThrows(IllegalArgumentException.class, () -> ws.command("matrix a", app));
        for (String file : List.of("trace.md", "matrix.md", "sources.md")) {
            assertTrue(Files.size(ws.directory().resolve(file)) > 0);
        }
        assertEquals(plan, DraftStore.loadDraft(ws.directory()).orElseThrow().plan());
        assertNull(app.state(live).plan());
        assertFalse(Files.exists(game.resolve("A/datapacks")));
    }

    @Test void revisionChangesWithEverythingAnotherOperatorCanReplace() throws Exception {
        var ws = new AuditWorkspace(game.resolve("A"));
        var live = pack("1", List.of(), true);
        Files.createDirectories(game.resolve("config/paxi/datapacks"));
        var app = applier(ws, live);
        Path instance = game.resolve(".matchpatch");
        Path config = game.resolve("config");
        var seen = new java.util.HashSet<String>();
        assertTrue(seen.add(ws.revision(app, instance, config)));
        assertFalse(seen.add(ws.revision(app, instance, config)));
        DraftStore.saveDraft(ws.directory(), new DraftState(null, null, null, "datapack", 5));
        assertTrue(seen.add(ws.revision(app, instance, config)));
        // Naming the destination already in use changes nothing.
        ws.command("target world", app);
        assertFalse(seen.add(ws.revision(app, instance, config)));
        Files.writeString(config.resolve("everycomp-entries.toml"), "");
        assertTrue(seen.add(ws.revision(app, instance, config)));
        ws.command("target config/paxi/datapacks", app);
        assertTrue(seen.add(ws.revision(app, instance, config)));
        Files.createDirectories(instance);
        Files.writeString(instance.resolve("companion-undo.json"), "{}");
        assertTrue(seen.add(ws.revision(app, instance, config)));
        var p = new dev.lasu.matchpatch.core.export.PatchPlan("1.20.1", "forge", "test", List.of(
                new dev.lasu.matchpatch.core.export.PatchPlan.TagAddition("a:p", List.of("a:x"))), List.of(), List.of());
        var q = new dev.lasu.matchpatch.core.export.PatchPlan("1.20.1", "forge", "test", List.of(
                new dev.lasu.matchpatch.core.export.PatchPlan.TagAddition("a:q", List.of("a:x"))), List.of(), List.of());
        var tagged = new RegistrySnapshot("1.20.1", "forge", "forge", "today", live.mods(), List.of(),
                Map.of("a:p", List.of("a:x"), "a:q", List.of("a:x")), List.of());
        app = new PersistentPackApplier(game, ws.directory().getParent().resolve("datapacks"), tagged, ignored -> tagged);
        app.apply("datapack", "world", p);
        assertTrue(seen.add(ws.revision(app, instance, config)));
        app.apply("datapack", "world", q);
        assertTrue(seen.add(ws.revision(app, instance, config)));
        // The same patch as before, but Undo now leads somewhere else.
        app.apply("datapack", "world", p);
        assertTrue(seen.add(ws.revision(app, instance, config)));
    }

    @Test void aFailedApplyPutsTheOldDraftBack() throws Exception {
        var ws = new AuditWorkspace(game.resolve("A"));
        var live = pack("1", List.of(), true);
        var app = applier(ws, live);
        var bad = new dev.lasu.matchpatch.core.export.PatchPlan("1.20.1", "forge", "test", List.of(
                new dev.lasu.matchpatch.core.export.PatchPlan.TagAddition("a:p", List.of("a:x"))), List.of(), List.of());
        var sent = new DraftState(bad, null, null, "datapack", 9);
        assertThrows(RuntimeException.class, () -> ws.apply(sent, app, "world", bad));
        assertTrue(DraftStore.loadDraft(ws.directory()).isEmpty());
        DraftStore.saveDraft(ws.directory(), new DraftState(null, null, null, "datapack", 3));
        String old = Files.readString(ws.directory().resolve(DraftStore.DRAFT_FILE));
        assertThrows(RuntimeException.class, () -> ws.apply(sent, app, "world", bad));
        assertEquals(old, Files.readString(ws.directory().resolve(DraftStore.DRAFT_FILE)));
    }

    @Test void worldLocalDraftAndExactSuppressionSurviveReopen() throws Exception {
        var a = new AuditWorkspace(game.resolve("A"));
        var b = new AuditWorkspace(game.resolve("B"));
        var live = pack("1", List.of(), true);
        var app = applier(a, live);
        DraftStore.saveDraft(a.directory(), new DraftState(null, null, null, "datapack", 3));
        assertTrue(DraftStore.loadDraft(b.directory()).isEmpty());
        String id = "empty_tag:a:missing";
        a.command("report", app);
        assertTrue(Files.readString(a.directory().resolve("report.md")).contains(id));
        assertThrows(IllegalArgumentException.class, () -> a.command("ignore a:missing", app));
        a.command("ignore " + id, app);
        var reopened = new AuditWorkspace(game.resolve("A"));
        assertTrue(DraftStore.loadDraft(reopened.directory()).isPresent());
        assertEquals(0, reopened.analyze(live).summary().brokenTagCount());
        assertEquals(1, b.analyze(live).summary().brokenTagCount());
        reopened.command("unignore " + id, app);
        assertEquals(1, reopened.analyze(live).summary().brokenTagCount());
    }

    @Test void compareKeepsBaselineAndIgnoresTagOrder() throws Exception {
        var a = new AuditWorkspace(game.resolve("A"));
        var app = applier(a, pack("1", List.of("a:a", "a:b"), true));
        assertThrows(IllegalArgumentException.class, () -> a.command("compare", app));
        a.command("baseline", app);
        byte[] before = Files.readAllBytes(a.directory().resolve("baseline.json"));
        app.refreshSnapshot(pack("1", List.of("a:b", "a:a"), true));
        assertTrue(a.command("compare", app).startsWith("0 differences"));
        app.refreshSnapshot(pack("2", List.of("a:b"), false));
        a.command("compare", app);
        String diff = Files.readString(a.directory().resolve("comparison.md"));
        assertTrue(diff.contains("1 → 2"));
        assertTrue(diff.contains("recipe a:soup` — Removed"));
        assertTrue(diff.contains("tag a:fruit` — Changed"));
        assertTrue(diff.contains("finding empty_tag:a:missing` — Removed"));
        assertArrayEquals(before, Files.readAllBytes(a.directory().resolve("baseline.json")));
    }

    @Test void comparisonChecksTheActivePatchEvenWhenRegistryMatchesTheBaseline() throws Exception {
        var a = new AuditWorkspace(game.resolve("A"));
        var live = pack("1", List.of(), true);
        var app = applier(a, live);
        a.command("baseline", app);
        app.refreshSnapshot(pack("1", List.of(), false));
        var empty = app.refreshedSnapshot();
        var applying = new PersistentPackApplier(game, game.resolve("A/datapacks"), live, path -> empty);
        applying.apply("datapack", new dev.lasu.matchpatch.core.export.PatchPlan("1.20.1", "forge", "test",
                List.of(), List.of(), List.of(), List.of("a:soup")));
        applying.refreshSnapshot(live);
        assertTrue(a.command("compare", applying).startsWith("0 differences"));
        assertTrue(Files.readString(a.directory().resolve("comparison.md")).contains("a:soup is still loaded"));
    }

    @Test void selectionMustBeAvailableAndDoesNotApplyAnything() throws Exception {
        var a = new AuditWorkspace(game.resolve("A"));
        var live = pack("1", List.of(), false);
        var app = applier(a, live);
        assertThrows(IllegalArgumentException.class, () -> a.command("target config/paxi/datapacks", app));
        Files.createDirectories(game.resolve("config/paxi/datapacks"));
        a.command("target config/paxi/datapacks", app);
        assertEquals("config/paxi/datapacks", a.target(app.state(live)));
        assertNull(app.state(live).plan());
        assertEquals("world", new AuditWorkspace(game.resolve("A")).target(app.state(live)));
        a.command("target world", app);
        assertEquals("world", a.target(app.state(live)));
    }
}
