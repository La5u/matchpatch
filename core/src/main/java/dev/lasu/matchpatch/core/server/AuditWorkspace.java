package dev.lasu.matchpatch.core.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.lasu.matchpatch.core.config.AlmostUnifiedConfig;
import dev.lasu.matchpatch.core.config.CompanionConfigBackup;
import dev.lasu.matchpatch.core.config.EveryCompatConfig;
import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.DuplicateGroup;
import dev.lasu.matchpatch.core.analyze.GapAnalyzer;
import dev.lasu.matchpatch.core.analyze.PackDiagnostics;
import dev.lasu.matchpatch.core.draft.DraftState;
import dev.lasu.matchpatch.core.draft.DraftStore;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import dev.lasu.matchpatch.core.export.PatchPlan;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/** World-local operator settings and portable, text-only audit output. */
public final class AuditWorkspace {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String BASELINE = "baseline.json";
    private static final String IGNORED = "ignored.txt";
    private final Path directory;
    private String selected;
    private record Scan(RegistrySnapshot live, AuditReport report) {}
    private volatile Scan lastScan;

    public AuditWorkspace(Path world) {
        directory = world.toAbsolutePath().normalize().resolve(".matchpatch");
    }

    public Path directory() {
        return directory;
    }

    /**
     * Identifies everything a client action can replace: the patch and its undo step, the destination, the draft, the
     * companion configs and their undo record. A request based on an older one is refused.
     */
    public String revision(PersistentPackApplier applier, Path instanceState, Path config) {
        String state = JSON.toJson(Arrays.asList(applier == null ? null : applier.history(),
                selected != null || applier == null ? selected : target(applier.state(applier.refreshedSnapshot())),
                content(directory.resolve(DraftStore.DRAFT_FILE)), content(instanceState.resolve(CompanionConfigBackup.FILE)),
                content(config.resolve(EveryCompatConfig.FILE_NAME)), content(config.resolve(AlmostUnifiedConfig.UNIFY_FILE)),
                content(config.resolve(AlmostUnifiedConfig.MATERIALS_FILE))));
        return UUID.nameUUIDFromBytes(state.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Saves a draft along with the patch it was made for, so reopening it over another patch gives a warning. */
    public void saveDraft(DraftState draft, PersistentPackApplier applier) throws IOException {
        String base = applier == null ? null : DraftState.baseOf(applier.state(applier.refreshedSnapshot()).plan());
        DraftStore.saveDraft(directory, new DraftState(draft.plan(), draft.everyCompatEdits(), draft.almostUnifiedEdits(),
                draft.format(), draft.savedAtEpochMs(), base));
    }

    /**
     * Keeps the staged edits on disk while the game reloads, in case that crashes. A failed apply puts the old draft
     * back, because the sender still shows its edits as unsaved.
     */
    public ApplyResult apply(DraftState draft, PersistentPackApplier applier, String target, PatchPlan plan) throws IOException {
        Path file = directory.resolve(DraftStore.DRAFT_FILE);
        String old = Files.exists(file) ? Files.readString(file) : null;
        saveDraft(draft, applier);
        try {
            return applier.apply(draft.format(), target, plan);
        } catch (RuntimeException failure) {
            try {
                if (old == null) DraftStore.clearDraft(directory);
                else DatapackExporter.writeToDirectory(directory, Map.of(DraftStore.DRAFT_FILE, old));
            } catch (IOException e) {
                failure.addSuppressed(e);
            }
            throw failure;
        }
    }

    private static String content(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file) : null;
        } catch (IOException e) {
            return "unreadable";
        }
    }

    public String target(ApplyState state) {
        if (selected != null) {
            if (state.availableTargets().stream().noneMatch(t -> t.id().equals(selected))) {
                throw new IllegalStateException("Selected destination unavailable. Use /mp target world.");
            }
            return selected;
        }
        return "datapack".equals(state.format())
                && state.availableTargets().stream().anyMatch(t -> t.id().equals(state.activeTarget()))
                ? state.activeTarget() : "world";
    }

    private Set<String> ignored() {
        Path file = directory.resolve(IGNORED);
        try {
            return Files.exists(file) ? new TreeSet<>(Files.readAllLines(file)) : new TreeSet<>();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read Match & Patch ignore rules", e);
        }
    }

    public AuditReport analyze(RegistrySnapshot live) {
        var rules = ignored();
        var report = GapAnalyzer.analyze(live, rules);
        lastScan = rules.isEmpty() ? new Scan(live, report) : null;
        return report;
    }

    public String command(String input, PersistentPackApplier applier) throws IOException {
        var live = applier.refreshedSnapshot();
        var state = applier.state(live);
        String[] parts = input.strip().split("\\s+", 2);
        String arg = parts.length == 2 ? parts[1] : "";
        switch (parts[0]) {
            case "trace" -> { return write("trace.md", PackDiagnostics.trace(live, arg)); }
            case "matrix" -> {
                if (arg.isBlank()) return write("matrix.md", PackDiagnostics.matrix(live));
                var mods = arg.split("\\s+");
                if (mods.length != 2) throw new IllegalArgumentException("Expected /mp matrix <mod> <mod>");
                return write("matrix.md", PackDiagnostics.matrix(live, mods[0], mods[1]));
            }
            case "sources" -> { return write("sources.md", PackDiagnostics.sources(live)); }
            case "simulate" -> {
                var draft = DraftStore.loadDraft(directory).orElseThrow(() ->
                        new IllegalArgumentException("Save a draft in /mp before simulating."));
                var plan = draft.plan();
                if (plan == null) throw new IllegalArgumentException("No recipe or tag plan saved in this draft.");
                if (!live.mcVersion().equals(plan.mcVersion()) || !live.loader().equals(plan.loader())) {
                    throw new IllegalArgumentException("Saved draft is for another loader or Minecraft version.");
                }
                return write("simulation.md", PackDiagnostics.simulate(applier.exportSnapshot(live), plan));
            }
        }
        if ("target".equals(parts[0])) {
            if (!arg.isEmpty()) {
                if (state.availableTargets().stream().noneMatch(t -> t.id().equals(arg))) {
                    throw new IllegalArgumentException("Unknown destination. Use /mp target to list choices.");
                }
                selected = arg;
            }
            return "Datapack destination for this session: " + target(state) + ". Choices: "
                    + String.join(", ", state.availableTargets().stream().map(ApplyState.Target::id).toList())
                    + ". Only world is local. Reopen /mp before applying.";
        }
        var rules = ignored();
        if ("unignore".equals(parts[0])) {
            if (!rules.remove(arg)) throw new IllegalArgumentException("No such ignore rule. See /mp report.");
            return saveRules(rules);
        }
        var scan = lastScan;
        var report = scan != null && scan.live() == live ? scan.report() : GapAnalyzer.analyze(live);
        var findings = findings(report);
        if ("ignore".equals(parts[0])) {
            if (!findings.containsKey(arg)) throw new IllegalArgumentException("Use an exact finding ID from /mp report.");
            rules.add(arg);
            return saveRules(rules);
        }
        if ("report".equals(input)) {
            var s = report.summary();
            var out = new StringBuilder("# Match & Patch compatibility report\n\n")
                    .append(live.loader()).append(" ").append(live.mcVersion()).append(" · ").append(live.generatedAt())
                    .append("\n\n").append(s.modsScanned()).append(" mods, ").append(s.itemsScanned()).append(" items, ")
                    .append(s.recipesScanned()).append(" recipes, ").append(s.woodGapCount()).append(" wood coverage gaps\n\n")
                    .append("## Findings\n\n");
            findings.forEach((id, detail) -> {
                if (!rules.contains(id)) row(out, id, detail);
            });
            out.append("\n## Ignored IDs\n\n");
            rules.forEach(id -> row(out, id, findings.getOrDefault(id, "No longer detected")));
            out.append("\n## Wood coverage gaps by wood set\n\n");
            report.woodMatrix().coverage().forEach((wood, coverage) -> {
                var missing = coverage.entrySet().stream().filter(e -> e.getValue() == 0)
                        .map(Map.Entry::getKey).sorted().toList();
                if (!missing.isEmpty()) row(out, wood, String.join(", ", missing));
            });
            out.append("\n## Scan limits\n\n");
            live.brokenTags().forEach((tag, missing) -> row(out, tag, "Missing references " + missing));
            live.skippedRecipes().forEach(id -> row(out, id, "Skipped recipe"));
            report.warnings().forEach(w -> row(out, "Warning", w));
            out.append("\n## Mods\n\n");
            live.mods().forEach(m -> row(out, m.modId(), m.version()));
            return write("report.md", out.toString());
        }
        var current = capture(live, findings);
        if ("baseline".equals(input)) return write(BASELINE, JSON.toJson(current));
        if (!"compare".equals(input)) throw new IllegalArgumentException("Unknown audit command");
        Path file = directory.resolve(BASELINE);
        if (!Files.isRegularFile(file)) throw new IllegalArgumentException("Run /mp baseline before updating the pack.");
        var before = JSON.fromJson(Files.readString(file), Baseline.class);
        if (before == null || before.entries() == null) throw new IOException("Invalid baseline file");
        var diff = new StringBuilder("# Match & Patch update comparison\n\n")
                .append(before.description()).append(" → ").append(current.description()).append("\n\n");
        diff.append("Includes ignored findings. Recipe changes include source JSON and live inputs and outputs.\n\n");
        var keys = new TreeSet<>(before.entries().keySet());
        keys.addAll(current.entries().keySet());
        int changes = 0;
        for (String id : keys) {
            String old = before.entries().get(id), now = current.entries().get(id);
            if (Objects.equals(old, now)) continue;
            changes++;
            String detail = old == null ? "Added" : now == null ? "Removed" : "Changed";
            if (id.startsWith("mod ")) detail += " (" + (old == null ? "absent" : old) + " → " + (now == null ? "absent" : now) + ")";
            row(diff, id, detail);
        }
        diff.append("\n## Active patch checks\n\n");
        if (state.plan() == null) diff.append("No active patch.\n");
        else {
            var issues = applier.activeIssues();
            if (issues.isEmpty()) diff.append("All requested effects confirmed.\n");
            issues.forEach(issue -> row(diff, "Review", issue));
        }
        return changes + " differences. " + write("comparison.md", diff.toString());
    }

    private String saveRules(Set<String> rules) throws IOException {
        write(IGNORED, String.join("\n", rules));
        return rules.size() + " ignored findings. Reopen /mp to refresh. Existing staged edits are unchanged.";
    }

    private String write(String file, String text) throws IOException {
        DraftStore.requireOwnFolder(directory);
        DatapackExporter.writeToDirectory(directory, Map.of(file, text));
        return "Saved in this world's .matchpatch/" + file;
    }

    private static void row(StringBuilder out, String id, String text) {
        out.append("- `").append(id.replace('\n', ' ').replace('\r', ' ')).append("` — ").append(clean(text)).append('\n');
    }

    private static String clean(String value) {
        return Objects.toString(value, "").replace('\n', ' ').replace('\r', ' ').replace('`', '\'')
                .replace("<", "&lt;").replace(">", "&gt;");
    }

    private static Map<String, String> findings(AuditReport report) {
        var lines = new TreeMap<String, String>();
        report.untaggedLookalikes().forEach(f -> lines.put(f.id(), Math.round(100 * f.confidence()) + "% · " + f.reason()));
        report.hardcodedRecipes().forEach(f -> lines.put(f.id(), Math.round(100 * f.confidence()) + "% · " + f.reason() + " → " + f.suggestedTag()));
        report.duplicateGroups().forEach(f -> lines.put(f.id(), f.items().stream().map(DuplicateGroup.Item::id).toList().toString()));
        report.recipeCollisions().forEach(f -> lines.put(f.id(), f.reason() + " · " + f.conflictingInput()));
        report.brokenTags().forEach(f -> lines.put(f.id(), f.reason() + " · " + f.recipeCount() + " recipes"));
        return lines;
    }

    private record Baseline(String description, Map<String, String> entries) {}

    private static Baseline capture(RegistrySnapshot live, Map<String, String> findings) {
        MessageDigest hash;
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        var entries = new TreeMap<String, String>();
        live.mods().forEach(m -> entries.put("mod " + m.modId(), Objects.toString(m.version(), "?")));
        live.recipes().forEach(r -> entries.put("recipe " + r.id(), digest(hash, JSON.toJson(r))));
        live.tags().forEach((tag, items) -> entries.put("tag " + tag, digest(hash, new TreeSet<>(items).toString())));
        live.brokenTags().forEach((tag, missing) -> entries.put("broken tag " + tag, new TreeSet<>(missing).toString()));
        live.skippedRecipes().forEach(id -> entries.put("skipped recipe " + id, "skipped"));
        findings.forEach((id, detail) -> entries.put("finding " + id, detail));
        return new Baseline(live.loader() + " " + live.mcVersion() + " " + live.generatedAt(), entries);
    }

    private static String digest(MessageDigest hash, String value) {
        return HexFormat.of().formatHex(hash.digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
