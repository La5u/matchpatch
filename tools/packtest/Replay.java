package dev.lasu.matchpatch.core.selftest;

import com.google.gson.Gson;
import dev.lasu.matchpatch.core.config.AlmostUnifiedState;
import dev.lasu.matchpatch.core.config.EveryCompatState;
import dev.lasu.matchpatch.core.draft.DraftStore;
import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.KubeJSExporter;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.core.server.AuditWorkspace;
import dev.lasu.matchpatch.core.server.PersistentPackApplier;
import dev.lasu.matchpatch.core.ui.MatchPatchController;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Offline replay of saved registry snapshots. Uses a fresh scratch world and never starts Minecraft. */
public final class Replay {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("Expected scratch directory and snapshot paths");
        Path game = Files.createTempDirectory(Path.of(args[0]), "replay-");
        var workspace = new AuditWorkspace(game.resolve("world"));
        for (int i = 1; i < args.length; i++) {
            RegistrySnapshot live;
            try (var reader = Files.newBufferedReader(Path.of(args[i]))) {
                live = new Gson().fromJson(reader, RegistrySnapshot.class);
            }
            var app = new PersistentPackApplier(game, game.resolve("world/datapacks"), live, pack -> live);
            long start = System.nanoTime();
            var report = workspace.analyze(live);
            System.out.println(args[i] + " " + report.summary() + " scanMs=" + (System.nanoTime() - start) / 1_000_000);
            var grids = UiSyncPayload.buildRecipeGrids(live, report);
            var payload = new UiSyncPayload.OpenUiPayload(report, app.state(live), null,
                    new EveryCompatState(false, false, null, null),
                    new AlmostUnifiedState(false, false, null, null, null), false, "This World", "datapack", grids, false,
                    UiSyncPayload.Diagnostics.gather(live, app.state(live), game, java.util.Map.of()));
            var bytes = PayloadCodec.encodeGzip(payload);
            var chunks = PayloadCodec.splitChunks(bytes, 24000);
            var client = PayloadCodec.decodeGzip(PayloadCodec.reassembleChunks(chunks), UiSyncPayload.OpenUiPayload.class);
            var host = new HeadlessUiHost(live);
            var ui = new MatchPatchController(host, client);
            for (int width : List.of(432, 640, 960)) {
                host.width = width;
                host.height = width == 432 ? 270 : width * 9 / 16;
                ui.init(width, host.height);
                for (String tab : List.of("items", "recipes", "conflicts", "wood", "diagnose", "draft")) {
                    if (!host.press("tab." + tab) && !host.buttons.containsKey("tab." + tab)) {
                        throw new AssertionError("Missing tab " + tab);
                    }
                    host.beginFrame();
                    ui.render(55, 60);
                    host.checkLayout(width + " " + tab);
                    if (width == 432 && (tab.equals("items") || tab.equals("recipes"))) host.press("selectShown");
                    if (tab.equals("diagnose")) {
                        var search = host.textBoxes.get("search");
                        search.accept("minecraft:oak_planks");
                        for (int kind = 0; kind < 6; kind++) {
                            ui.render(55, 60);
                            host.checkLayout(width + " diagnose category " + kind);
                            if (!host.press("diagnose.kind")) throw new AssertionError("Missing filter");
                        }
                        search.accept("");
                    }
                    if (tab.equals("draft")) {
                        if (!host.press("draft.review")) throw new AssertionError("Review unavailable");
                        ui.render(60, 70);
                        host.checkLayout(width + " review");
                        host.press("draft.review");
                    }
                }
            }
            if (!host.problems.isEmpty()) throw new AssertionError(host.problems);
            System.out.println(grids.size() + " grids, " + chunks.size() + " chunks, " + ui.stagedCount() + " staged");
            if (ui.stagedCount() > 0) {
                if (!host.press("action.apply") || host.request == null) throw new AssertionError("No apply request");
                var plan = host.request.plan();
                var clashes = dev.lasu.matchpatch.core.analyze.PlanCollisionChecker.check(live, plan, report.recipeCollisions());
                System.out.println("Bulk selection conflicts " + clashes.size() + " " + clashes.stream().limit(3).toList());
                DraftStore.saveDraft(workspace.directory(), new DraftState(plan, null, null, "datapack", 1));
                workspace.command("simulate", app);
                if (app.state(live).plan() != null) throw new AssertionError("Simulation applied the draft");
                System.out.println("Generated files " + DatapackExporter.export(live, plan).size() + " datapack, "
                        + KubeJSExporter.export(live, plan).size() + " KubeJS");
            }
            for (String command : List.of("trace minecraft:crafting_table", "sources", "matrix",
                    "matrix minecraft create", "report")) {
                System.out.println(command + " · " + workspace.command(command, app));
            }
            if (i == 1) {
                workspace.command("baseline", app);
                if (!workspace.command("compare", app).startsWith("0 differences")) throw new AssertionError("Unstable baseline");
            } else System.out.println(workspace.command("compare", app));
            if (!report.untaggedLookalikes().isEmpty()) {
                var id = report.untaggedLookalikes().get(0).id();
                if (!Files.readString(workspace.directory().resolve("report.md")).contains(id)) throw new AssertionError(id);
                workspace.command("ignore " + id, app);
                if (workspace.analyze(live).untaggedLookalikes().stream().anyMatch(f -> f.id().equals(id))) throw new AssertionError(id);
                workspace.command("unignore " + id, app);
            }
        }
        System.out.println("PASS");
    }
}
