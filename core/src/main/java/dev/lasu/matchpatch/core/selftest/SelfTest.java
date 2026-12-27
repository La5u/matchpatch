package dev.lasu.matchpatch.core.selftest;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.GapAnalyzer;
import dev.lasu.matchpatch.core.analyze.RecipeConditions;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.ui.MatchPatchController;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Drives the real UI controller without a screen against a running server: renders every tab at several sizes,
 * applies every suggested fix, edits a recipe by hand, disables a conflicting recipe, then checks Undo and Reset.
 * Started by the loaders when the system property {@code matchpatch.selftest} names an output directory.
 */
public final class SelfTest {
    public static final String PROPERTY = "matchpatch.selftest";
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();
    private static final int[][] SIZES = {{432, 270}, {640, 360}, {960, 540}};
    private static final String[] TABS = {"items", "recipes", "conflicts", "wood", "diagnose", "draft"};

    /** What the loader provides. Calls come from a worker thread, never the server thread. */
    public interface Server {
        /** Opens the screen the way /matchpatch does: a fresh scan plus the current draft and apply state. */
        OpenUiPayload open() throws IOException;

        ActionResponse handle(ActionRequest request) throws IOException;

        /** A fresh registry scan. */
        RegistrySnapshot snapshot();
    }

    public record Step(String name, boolean ok, long millis, String message, List<String> details) {}

    private final Server server;
    private final Path out;
    private final List<Step> steps = new ArrayList<>();
    private RegistrySnapshot snapshot;
    private HeadlessUiHost host;
    private MatchPatchController controller;
    /** The registries after the initial reset and after each successful apply. */
    private final List<RegistrySnapshot> history = new ArrayList<>();
    /** Changes a plain reload made on its own (e.g. two mods fighting over one recipe file); undo cannot fix those. */
    private final Set<String> reloadNoise = new TreeSet<>();
    private String lastMessage;

    private SelfTest(Server server, Path out) {
        this.server = server;
        this.out = out;
    }

    public static Path outputDir() {
        String value = System.getProperty(PROPERTY);
        return value == null || value.isBlank() ? null : Path.of(value);
    }

    /** Runs every step and writes {@code report.json}. Never throws. */
    public static boolean run(Server server, Path out) {
        var test = new SelfTest(server, out);
        try {
            Files.createDirectories(out);
            test.runAll();
        } catch (Throwable e) {
            test.steps.add(new Step("aborted", false, 0, String.valueOf(e), List.of(stack(e))));
        }
        boolean ok = test.steps.stream().allMatch(Step::ok);
        try {
            var report = new LinkedHashMap<String, Object>();
            report.put("ok", ok);
            report.put("steps", test.steps);
            write(out.resolve("report.json"), JSON, report);
        } catch (IOException ignored) {
            // Nothing else can be reported.
        }
        return ok;
    }

    private void runAll() throws IOException {
        long start = System.nanoTime();
        RegistrySnapshot baseline = server.snapshot();
        long scanMillis = millisSince(start);
        start = System.nanoTime();
        AuditReport audit = GapAnalyzer.analyze(baseline);
        long auditMillis = millisSince(start);
        write(out.resolve("snapshot.json"), COMPACT, baseline);
        write(out.resolve("audit.json"), JSON, audit);
        steps.add(new Step("scan", true, scanMillis + auditMillis,
                "scan " + scanMillis + " ms, audit " + auditMillis + " ms", List.of(
                        "mods " + baseline.mods().size(), "items " + baseline.items().size(),
                        "tags " + baseline.tags().size(), "recipes " + baseline.recipes().size(),
                        "fluids " + baseline.fluids().buckets().size(), "fluid tags " + baseline.fluids().tags().size(),
                        "skipped recipes " + baseline.skippedRecipes().size(),
                        "summary " + audit.summary())));

        // Start clean so that a previous run cannot leak into this one.
        step("reset before", () -> {
            open();
            pressDraftReset();
            history.add(server.snapshot());
            return "ok";
        }, true);

        step("render", this::renderAll, true);
        step("search", () -> {
            open();
            for (String tab : TABS) {
                host.press("tab." + tab);
                var box = host.textBoxes.get("search");
                if (box != null) {
                    box.accept("copper");
                    render();
                    box.accept("");
                }
            }
            return "ok";
        }, true);

        step("fix all", () -> {
            open();
            int before = controller.stagedCount();
            List<String> pressed = new ArrayList<>();
            for (String tab : new String[]{"items", "recipes"}) {
                host.press("tab." + tab);
                render();
                var button = host.buttons.get("selectShown");
                if (button != null && button.active && button.label.startsWith("Select")) {
                    host.press("selectShown");
                    pressed.add(tab);
                }
            }
            int staged = controller.stagedCount();
            if (staged == before) {
                return "nothing to fix (" + pressed + ")";
            }
            String message = apply();
            AuditReport after = GapAnalyzer.analyze(history.get(history.size() - 1));
            return "staged " + staged + "; " + message + " | after: " + after.summary();
        }, true);

        step("manual recipe edit", () -> manualEdit(System.getProperty(PROPERTY + ".recipe")), true);
        String mixed = System.getProperty(PROPERTY + ".mixedRecipe");
        if (mixed != null) step("mixed recipe edit", () -> manualEdit(mixed), true);

        step("fluid recipe edit", this::fluidEdits, true);

        step("disable conflicting recipe", this::disableConflict, true);

        step("disable and revert any recipe", this::disableAndRevert, true);

        step("undo", () -> {
            open();
            if (!host.press("action.undo")) {
                return "undo button inactive";
            }
            String message = answer();
            if (history.size() < 2) {
                return message + " (nothing applied before)";
            }
            List<String> diff = withoutNoise(diff(history.get(history.size() - 2), server.snapshot()));
            if (!diff.isEmpty()) {
                throw new Failure("Undo did not restore the previous state", diff);
            }
            return message + noiseNote();
        }, true);

        step("reset", () -> {
            open();
            pressDraftReset();
            // Compare with the state after "reset before": the startup scan may include a pack left by a killed run.
            List<String> diff = withoutNoise(diff(history.get(0), server.snapshot()));
            if (!diff.isEmpty()) {
                throw new Failure("Reset did not restore the original registries", diff);
            }
            return "original state restored" + noiseNote();
        }, true);
    }

    private interface Body {
        String run() throws IOException;
    }

    private static final class Failure extends RuntimeException {
        final List<String> details;

        Failure(String message, List<String> details) {
            super(message);
            this.details = details.size() > 50 ? details.subList(0, 50) : details;
        }
    }

    private void step(String name, Body body, boolean required) {
        long start = System.nanoTime();
        try {
            String message = body.run();
            var problems = host == null ? List.<String>of() : List.copyOf(host.problems);
            if (host != null) host.problems.clear();
            steps.add(new Step(name, problems.isEmpty(), millisSince(start), message, problems));
        } catch (Failure e) {
            steps.add(new Step(name, false, millisSince(start), e.getMessage(), e.details));
        } catch (Throwable e) {
            steps.add(new Step(name, !required, millisSince(start), String.valueOf(e), List.of(stack(e))));
        }
    }

    private void open() throws IOException {
        OpenUiPayload payload = server.open();
        snapshot = server.snapshot();
        host = new HeadlessUiHost(snapshot);
        controller = new MatchPatchController(host, payload);
        resize(432, 270);
    }

    private void resize(int width, int height) {
        host.width = width;
        host.height = height;
        controller.init(width, height);
    }

    private void render() {
        render(0, 0);
    }

    private void render(int mouseX, int mouseY) {
        host.beginFrame();
        controller.render(mouseX, mouseY);
    }

    private String renderAll() throws IOException {
        open();
        var times = new ArrayList<String>();
        for (int[] size : SIZES) {
            resize(size[0], size[1]);
            for (String tab : TABS) {
                host.press("tab." + tab);
                String where = size[0] + "x" + size[1] + " " + tab;
                long start = System.nanoTime();
                for (int i = 0; i < 5; i++) {
                    render(size[0] / 3, size[1] / 3);
                }
                long average = millisSince(start) / 5;
                host.checkLayout(where);
                if (average > 20) {
                    host.problems.add(where + ": render takes " + average + " ms a frame");
                }
                times.add(where + " " + average + " ms");
            }
        }
        return String.join(", ", times);
    }

    /** A painting has a distinctive pattern. An arbitrary one-input recipe could turn into every wooden button. */
    private String manualEdit(String requested) throws IOException {
        open();
        String target = requested == null ? "minecraft:painting" : requested;
        host.press("tab.recipes");
        host.textBoxes.get("search").accept(target);
        render();
        int listRight = host.width / 2;
        var rows = host.icons.stream().filter(icon -> icon.x() < listRight).toList();
        for (var row : rows) {
            int before = controller.stagedCount();
            controller.mouseClicked(row.x() + 4, row.y() + 4, 0);
            if (!target.equals(controller.selectedRecipeId())) continue;
            render();
            var slots = host.icons.stream().filter(icon -> icon.x() >= listRight).toList();
            for (var slot : slots) {
                controller.mouseClicked(slot.x() + 4, slot.y() + 4, 0);
                var search = host.textBoxes.get("slot.search");
                if (search == null) {
                    continue;
                }
                if (host.textBoxes.containsKey("fluid.amount")) {
                    host.press("slot.back");
                    continue;
                }
                String tag = "#minecraft:planks";
                search.accept(tag);
                render();
                var choices = host.icons.stream().filter(icon -> icon.x() >= listRight && icon.y() > slot.y()).toList();
                if (choices.isEmpty()) {
                    host.press("slot.back");
                    render();
                    continue;
                }
                var choice = choices.get(0);
                if ("minecraft:barrier".equals(choice.itemId())) {
                    throw new Failure("The picker offered an empty tag for \"planks\"", List.of());
                }
                controller.mouseClicked(choice.x() + 4, choice.y() + 4, 0);
                host.press("slot.back");
                render();
                String output = host.press("output.plus") ? "output +1" : "output locked";
                int staged = controller.stagedCount() - before;
                if (staged <= 0) {
                    throw new Failure("Picking " + choice.itemId() + " staged nothing", List.of());
                }
                String recipe = controller.selectedRecipeId();
                var previous = snapshot.recipes().stream().filter(r -> recipe.equals(r.id())).findFirst().orElseThrow();
                var fluids = new RecipeConditions(snapshot).fluids(previous);
                String message = apply();
                var live = server.snapshot();
                var edited = live.recipes().stream().filter(r -> recipe.equals(r.id())).findFirst().orElseThrow();
                var grid = UiSyncPayload.recipeGrid(edited, null, new RecipeConditions(live));
                if (!grid.slots3x3().contains(List.of(tag))) {
                    throw new Failure("Expected " + tag + " after reload in " + recipe, List.of(grid.toString()));
                }
                if (!fluids.equals(grid.fluids())) {
                    throw new Failure("Item edit changed a fluid in " + recipe, List.of(fluids.toString(), grid.toString()));
                }
                return "slot -> " + tag + ", " + output + " in " + recipe + "; " + message
                        + (reloadNoise.isEmpty() ? "" : " | reload noise: " + reloadNoise);
            }
        }
        if (requested != null
                || snapshot.recipes().stream().anyMatch(recipe -> target.equals(recipe.id()) && recipe.rewritable())) {
            throw new Failure("Could not edit " + target + " through the item picker", List.of());
        }
        return "no editable " + target;
    }

    /** Visit a simple input and output per supported serializer, then check the reloaded resources. */
    private String fluidEdits() throws IOException {
        open();
        var catalog = snapshot.fluids();
        if (!catalog.contains("minecraft:water")) throw new Failure("Water missing from fluid registry", List.of());
        var conditions = new RecipeConditions(snapshot);
        record Target(RecipeInfo recipe, RecipeFluids.Stack fluid, int row, String selector) {}
        var targets = new TreeMap<String, Target>();
        String extra = System.getProperty(PROPERTY + ".fluidRecipe");
        String result = System.getProperty(PROPERTY + ".fluidResult");
        for (var recipe : snapshot.recipes()) {
            if (!RecipeFluids.supported(recipe.type())) continue;
            var fluids = conditions.fluids(recipe);
            for (int i = 0; i < Math.min(fluids.size(), 4); i++) {
                var fluid = fluids.get(i);
                if (!fluid.editable() || !catalog.contains(fluid.selector()) || fluid.amount() >= Integer.MAX_VALUE) continue;
                String key = (recipe.id().equals(extra) ? extra : recipe.type()) + (fluid.output() ? " output" : " input");
                String selector = fluid.selector();
                if (!fluid.output() && "minecraft:water".equals(selector) && catalog.contains("#minecraft:water")) {
                    selector = "#minecraft:water";
                } else if (fluid.output() && recipe.id().equals(extra) && result != null) {
                    selector = result;
                }
                var target = new Target(recipe, fluid, i, selector);
                if (!targets.containsKey(key) || "minecraft:water".equals(fluid.selector())) targets.put(key, target);
            }
        }
        if (extra != null && targets.values().stream().noneMatch(t -> t.recipe().id().equals(extra))) {
            throw new Failure("No editable fluid in " + extra, List.of());
        }
        if (targets.isEmpty()) return "no editable fluid stacks";
        host.press("tab.recipes");
        int before = controller.stagedCount();
        var changes = new ArrayList<String>();
        for (var target : targets.values()) {
            String id = target.recipe().id();
            var fluid = target.fluid();
            host.textBoxes.get("search").accept(id);
            render();
            if (!id.equals(controller.selectedRecipeId())) throw new Failure("Cannot select " + id, List.of());
            var buttons = host.buttons.get("recipe.disable");
            controller.mouseClicked(buttons.x + 8, buttons.y + buttons.height + 8 + target.row() * 14, 0);
            var amount = host.textBoxes.get("fluid.amount");
            if (amount == null) throw new Failure("Missing fluid editor in " + id, List.of(fluid.toString()));
            if (!fluid.selector().equals(target.selector())) {
                host.textBoxes.get("slot.search").accept(target.selector());
                render();
                var stage = host.buttons.get("fluid.stage");
                controller.mouseClicked(stage.x + 5, stage.y + 45, 0);
            }
            long next = fluid.amount() + 1;
            amount.accept(Long.toString(next));
            render();
            host.checkLayout("fluid picker " + id);
            if (!host.press("fluid.stage")) throw new Failure("Failed to stage fluid in " + id, List.of());
            changes.add(id + (fluid.output() ? " out " : " in ") + next + " " + target.selector());
        }
        if (controller.stagedCount() - before != targets.size()) throw new Failure("Lost a fluid edit", changes);
        String message = apply();
        var live = server.snapshot();
        var reloaded = new RecipeConditions(live);
        for (var target : targets.values()) {
            String id = target.recipe().id();
            var fluid = target.fluid();
            var recipe = live.recipes().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
            String expected = target.selector();
            if (!recipe.ingredients().equals(target.recipe().ingredients())) {
                throw new Failure("Fluid edit changed an item in " + id, List.of(target.recipe().ingredients().toString(),
                        recipe.ingredients().toString()));
            }
            if (reloaded.fluids(recipe).stream().noneMatch(f -> f.slot() == fluid.slot() && f.output() == fluid.output()
                    && f.selector().equals(expected) && f.amount() == fluid.amount() + 1)) {
                throw new Failure("Wrong fluid after reload in " + id, List.of(expected, recipe.rawJson()));
            }
        }
        return changes + " | " + message;
    }

    /** Ticks the checkbox of the first conflict row that stages something, then applies it. */
    private String disableConflict() throws IOException {
        open();
        host.press("tab.conflicts");
        render();
        int before = controller.stagedCount();
        // Prefer the one-click "drop every clash of this mod" button on a selected conflict.
        for (int y = 30; y < host.height - 30; y += 6) {
            controller.mouseClicked(host.width / 4, y, 0);
            render();
            var drop = host.buttons.get("conflict.dropmod");
            String label = drop == null ? null : drop.label;
            if (host.press("conflict.dropmod")) {
                render();
                if (label.startsWith("Re-enable")) {
                    // Already dropped (by an earlier step): this click restored them, the next drops them again.
                    before = controller.stagedCount();
                    if (!host.press("conflict.dropmod")) throw new Failure("Drop-mod button vanished", List.of(label));
                    render();
                }
                // Rewrites of a disabled recipe stop counting, so the staged total can stay flat: check the game instead.
                int dropped = Integer.parseInt(label.replaceAll("\\D+", " ").strip().split(" ")[0]);
                var removed = new java.util.HashSet<>(history.get(history.size() - 1).recipes().stream()
                        .map(r -> r.id()).toList());
                String message = apply();
                server.snapshot().recipes().forEach(r -> removed.remove(r.id()));
                if (removed.size() < dropped) {
                    throw new Failure("Only " + removed.size() + " of " + dropped + " dropped recipes are gone",
                            List.of(label, message));
                }
                return "dropped " + dropped + " clashing recipes (" + removed.size() + " now gone); " + message;
            }
        }
        for (int y = 30; y < host.height - 30; y += 2) {
            controller.mouseClicked(12, y, 0);
            if (controller.stagedCount() != before) {
                render();
                var removed = new TreeSet<String>();
                snapshot.recipes().forEach(r -> removed.add(r.id()));
                String message = apply();
                server.snapshot().recipes().forEach(r -> removed.remove(r.id()));
                if (removed.size() != 1) throw new Failure("Expected one disabled recipe", List.copyOf(removed));
                return "disabled " + removed.first() + "; " + message;
            }
        }
        return "no conflict row to toggle";
    }

    /** Finds a vanilla recipe nothing flagged, disables it from the editor, applies, then reverts and applies. */
    private String disableAndRevert() throws IOException {
        open();
        host.press("tab.recipes");
        render();
        var search = host.textBoxes.get("search");
        if (search == null) {
            throw new Failure("Recipes tab has no search box", List.of());
        }
        String target = "minecraft:painting";
        search.accept(target);
        render();
        int listRight = host.width / 2;
        for (var row : host.icons.stream().filter(icon -> icon.x() < listRight).toList()) {
            controller.mouseClicked(row.x() + 4, row.y() + 4, 0);
            render();
            if (target.equals(controller.selectedRecipeId())) {
                break;
            }
        }
        if (!target.equals(controller.selectedRecipeId())) {
            throw new Failure("Searching the Recipes tab did not find " + target, List.of());
        }
        if (!host.press("recipe.disable")) {
            throw new Failure("Disable button inactive for " + target, List.of());
        }
        render();
        String disabled = apply();
        if (server.snapshot().recipes().stream().anyMatch(recipe -> recipe.id().equals(target))) {
            throw new Failure(target + " still loads after disabling it", List.of(disabled));
        }
        open();
        host.press("tab.recipes");
        render();
        host.textBoxes.get("search").accept(target);
        render();
        for (var row : host.icons.stream().filter(icon -> icon.x() < listRight).toList()) {
            controller.mouseClicked(row.x() + 4, row.y() + 4, 0);
            render();
            if (target.equals(controller.selectedRecipeId())) {
                break;
            }
        }
        if (!host.press("recipe.revert")) {
            throw new Failure("Revert button inactive for disabled " + target, List.of());
        }
        render();
        String reverted = apply();
        if (server.snapshot().recipes().stream().noneMatch(recipe -> recipe.id().equals(target))) {
            throw new Failure(target + " did not come back after Revert", List.of(reverted));
        }
        return "disabled and restored " + target;
    }

    private void pressDraftReset() throws IOException {
        host.press("tab.draft");
        render();
        if (!host.press("action.reset")) {
            return;
        }
        if (!host.press("action.reset")) {
            throw new Failure("Second Reset All click was ignored", List.of());
        }
        answer();
    }

    private String apply() throws IOException {
        String format = System.getProperty(PROPERTY + ".format");
        if (format != null) {
            host.press("tab.draft");
            render();
            if ("kubejs".equals(format) != host.buttons.get("format").label.equals("KubeJS")) {
                if (!host.press("format")) throw new Failure("Cannot select " + format, List.of());
            }
        }
        if (!host.press("action.apply")) {
            throw new Failure("Apply button inactive", List.of(controller.statusMessage()));
        }
        if (format != null && !format.equals(host.request.format())) throw new Failure("Expected " + format, List.of());
        try {
            return answer() + (format == null ? "" : " (" + format + ")");
        } finally {
            // A flagged apply ("Minecraft discarded part of the patch") still wrote and reloaded the pack.
            if (lastMessage != null && lastMessage.contains("Applied ")) {
                history.add(server.snapshot());
                if (history.size() == 2) {
                    // The first apply only adds tags and rewrites recipes, so a recipe that vanished was dropped by
                    // the reload itself (e.g. two mods shipping the same recipe file).
                    diff(history.get(0), history.get(1)).stream()
                            .filter(line -> line.startsWith("recipe missing ")).forEach(reloadNoise::add);
                }
            }
        }
    }

    /** Sends the request the controller produced and feeds the answer back. */
    private String answer() throws IOException {
        ActionRequest request = Objects.requireNonNull(host.request, "the controller sent nothing");
        host.request = null;
        ActionResponse response = server.handle(request);
        lastMessage = response.message();
        controller.onActionResponse(response);
        render();
        if (!response.ok() || response.confirmApply()) {
            throw new Failure(request.type() + " failed: " + response.message(), List.of());
        }
        return request.type() + ": " + response.message();
    }

    private List<String> withoutNoise(List<String> diff) {
        return diff.stream().filter(line -> !reloadNoise.contains(line)).toList();
    }

    private String noiseNote() {
        return reloadNoise.isEmpty() ? "" : " (ignored reload noise: " + reloadNoise + ")";
    }

    private static List<String> diff(RegistrySnapshot expected, RegistrySnapshot actual) {
        var problems = new ArrayList<String>();
        var expectedTags = tags(expected);
        var actualTags = tags(actual);
        for (var entry : expectedTags.entrySet()) {
            var other = actualTags.get(entry.getKey());
            if (!entry.getValue().equals(other)) {
                problems.add("tag #" + entry.getKey() + " " + entry.getValue().size() + " -> "
                        + (other == null ? "missing" : other.size()));
            }
        }
        actualTags.keySet().stream().filter(tag -> !expectedTags.containsKey(tag))
                .forEach(tag -> problems.add("new tag #" + tag));
        var expectedRecipes = recipes(expected);
        var actualRecipes = recipes(actual);
        for (var entry : expectedRecipes.entrySet()) {
            String other = actualRecipes.get(entry.getKey());
            if (other == null) {
                problems.add("recipe missing " + entry.getKey());
            } else if (!other.equals(entry.getValue())) {
                problems.add("recipe changed " + entry.getKey());
            }
        }
        actualRecipes.keySet().stream().filter(id -> !expectedRecipes.containsKey(id))
                .forEach(id -> problems.add("new recipe " + id));
        return problems;
    }

    private static Map<String, TreeSet<String>> tags(RegistrySnapshot snapshot) {
        var tags = new TreeMap<String, TreeSet<String>>();
        snapshot.tags().forEach((tag, members) -> {
            if (!members.isEmpty()) tags.put(tag, new TreeSet<>(members));
        });
        return tags;
    }

    private static Map<String, String> recipes(RegistrySnapshot snapshot) {
        var recipes = new TreeMap<String, String>();
        var conditions = new RecipeConditions(snapshot);
        for (RecipeInfo recipe : snapshot.recipes()) {
            recipes.put(recipe.id(), recipe.resultItem() + "x" + recipe.resultCount() + " " + recipe.ingredients()
                    + " " + conditions.fluids(recipe));
        }
        return recipes;
    }

    private static long millisSince(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static String stack(Throwable e) {
        var text = new StringWriter();
        e.printStackTrace(new PrintWriter(text));
        String value = text.toString();
        return value.length() > 4000 ? value.substring(0, 4000) : value;
    }

    private static void write(Path file, Gson gson, Object value) throws IOException {
        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            gson.toJson(value, writer);
        }
    }
}
