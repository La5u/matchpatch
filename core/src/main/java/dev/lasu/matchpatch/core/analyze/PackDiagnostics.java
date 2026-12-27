package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static dev.lasu.matchpatch.core.analyze.RecipeConditions.resourceId;

/** Read-only diagnostics over live registry data. No guesses about loot tables or world generation. */
public final class PackDiagnostics {
    private static final Pattern SELECTOR = Pattern.compile("#?(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+");
    private static final String LIMITS = """
            Only fixed recipe outputs and visible ingredients are indexed. Inputs can include alternatives.
            Check loot, mining, trades, quests and scripted or dynamic recipes before declaring an item unobtainable.

            """;

    private PackDiagnostics() {}

    private static StringBuilder header(String name, RegistrySnapshot live) {
        return new StringBuilder("# ").append(name).append("\n\n")
                .append(live.loader()).append(' ').append(live.mcVersion()).append(" · ")
                .append(live.recipes().size()).append(" recipes scanned · ")
                .append(live.skippedRecipes().size()).append(" skipped\n\n");
    }

    private static String selector(String value) {
        if (value == null || !SELECTOR.matcher(value).matches()) {
            throw new IllegalArgumentException("Expected an item ID or #tag");
        }
        return value.startsWith("#") ? "#" + resourceId(value.substring(1)) : resourceId(value);
    }

    private static String input(IngredientRef ref) {
        return switch (ref.kind()) {
            case "item" -> resourceId(ref.value());
            case "tag" -> "#" + resourceId(ref.value().startsWith("#") ? ref.value().substring(1) : ref.value());
            default -> null;
        };
    }

    private static boolean fixed(RecipeInfo recipe) {
        return recipe.resultItem() != null && !recipe.resultItem().isBlank()
                && !"minecraft:air".equals(recipe.resultItem()) && recipe.resultCount() > 0;
    }

    private static final class Graph {
        final TagIndex tags;
        final RecipeConditions conditions;
        final RegistrySnapshot snapshot;
        final Map<String, List<RecipeInfo>> producers = new HashMap<>();
        final Map<String, List<RecipeInfo>> consumers = new TreeMap<>();

        Graph(RegistrySnapshot live) {
            snapshot = live;
            tags = new TagIndex(live);
            conditions = new RecipeConditions(live, tags);
            for (var recipe : live.recipes().stream().sorted(Comparator.comparing(RecipeInfo::id)).toList()) {
                if (fixed(recipe)) producers.computeIfAbsent(recipe.resultItem(), k -> new ArrayList<>()).add(recipe);
                var seen = new HashSet<String>();
                for (var ref : recipe.ingredients()) {
                    String key = input(ref);
                    if (key != null && seen.add(key)) consumers.computeIfAbsent(key, k -> new ArrayList<>()).add(recipe);
                }
            }
        }

        String missing(String item) {
            return tags.itemIds().isEmpty() || tags.itemIds().contains(item)
                    ? "no fixed recipe output" : "missing from the scanned item registry";
        }
    }

    public static String trace(RegistrySnapshot live, String itemId) {
        String root = selector(itemId);
        var out = header("Recipe trace for `" + root + "`", live).append(LIMITS);
        new Trace(new Graph(live), out).visit(root, 0, 1);
        return out.toString();
    }

    private static final class Trace {
        private final Graph graph;
        private final StringBuilder out;
        private final Set<String> expanded = new HashSet<>();
        private final Set<String> path = new HashSet<>();
        private int remaining = 600;

        Trace(Graph graph, StringBuilder out) {
            this.graph = graph;
            this.out = out;
        }

        private boolean line(int depth, String text) {
            if (remaining <= 0) return false;
            out.append("  ".repeat(depth)).append("- ").append(text).append('\n');
            if (--remaining == 0) out.append("\nTrace limit reached. Trace a sub-item separately.\n");
            return remaining > 0;
        }

        void visit(String key, int depth, long count) {
            if (remaining <= 0) return;
            String label = (count > 1 ? count + " × " : "") + "`" + key + "`";
            if (path.contains(key)) { line(depth, label + " — cycle on this route"); return; }
            if (expanded.contains(key)) { line(depth, label + " — see earlier branch"); return; }
            if (depth >= 14) { line(depth, label + " — depth limit"); return; }
            expanded.add(key);
            path.add(key);
            if (key.startsWith("#")) {
                var members = graph.tags.members(key);
                line(depth, label + (members.isEmpty() ? " — empty or unresolved tag" : " — " + members.size() + " alternatives"));
                for (String item : members.stream().limit(8).toList()) visit(item, depth + 1, 1);
                if (members.size() > 8) line(depth + 1, (members.size() - 8) + " other members omitted");
            } else {
                var producers = graph.producers.getOrDefault(key, List.of());
                line(depth, label + (producers.isEmpty() ? " — " + graph.missing(key) : ""));
                for (var recipe : producers) {
                    if (!line(depth + 1, "`" + recipe.id() + "` → " + recipe.resultCount() + " via " + recipe.type())) break;
                    var fluids = graph.conditions.fluids(recipe).stream().filter(stack -> !stack.output()).toList();
                    if (recipe.ingredients().isEmpty() && fluids.isEmpty()) line(depth + 2, "No visible inputs");
                    for (var fluid : fluids) {
                        line(depth + 2, "Fluid " + fluid.describe(graph.snapshot.loader(), recipe.type())
                                + (graph.snapshot.fluids().available() && !graph.snapshot.fluids().contains(fluid.selector())
                                    ? " (missing or empty)" : ""));
                    }
                    var counts = new LinkedHashMap<String, Long>();
                    for (var ref : recipe.ingredients()) {
                        if (remaining <= 0) break;
                        String child = input(ref);
                        if (child == null) line(depth + 2, "Unresolved custom ingredient `" + ref.value() + "`");
                        else counts.merge(child, (long) ref.count(), Long::sum);
                    }
                    for (var entry : counts.entrySet()) {
                        if (remaining <= 0) break;
                        visit(entry.getKey(), depth + 2, entry.getValue());
                    }
                }
            }
            path.remove(key);
        }
    }

    public static String sources(RegistrySnapshot live) {
        var graph = new Graph(live);
        var out = header("Possible missing acquisition routes", live).append(LIMITS)
                .append("## Empty ingredient tags\n\n");
        graph.consumers.forEach((key, recipes) -> {
            if (key.startsWith("#") && graph.tags.members(key).isEmpty()) {
                appendConsumers(out, key, "empty or unresolved", recipes);
            }
        });
        out.append("\n## Unresolved fluids and empty fluid tags\n\n");
        if (!live.fluids().available()) {
            out.append("Fluid registry unavailable in this scan.\n");
        } else {
            for (var recipe : live.recipes()) {
                for (var stack : graph.conditions.fluids(recipe)) {
                    if (live.fluids().contains(stack.selector())) continue;
                    out.append("- `").append(recipe.id()).append(stack.output() ? "` produces " : "` needs ")
                            .append(stack.describe(live.loader(), recipe.type())).append('\n');
                }
            }
        }
        out.append("\n## Direct item inputs without a visible producer\n\n");
        graph.consumers.forEach((key, recipes) -> {
            if (!key.startsWith("#") && !graph.producers.containsKey(key)) {
                appendConsumers(out, key, graph.missing(key), recipes);
            }
        });
        out.append("\n## Tags with no fixed recipe for any member\n\n");
        graph.consumers.forEach((key, recipes) -> {
            if (!key.startsWith("#")) return;
            var members = graph.tags.members(key);
            if (!members.isEmpty() && members.stream().noneMatch(graph.producers::containsKey)) {
                appendConsumers(out, key, members.size() + " members, check non-recipe sources", recipes);
            }
        });
        return out.toString();
    }

    private static void appendConsumers(StringBuilder out, String key, String issue, List<RecipeInfo> consumers) {
        out.append("- `").append(key).append("` — ").append(issue).append(" · ").append(consumers.size())
                .append(consumers.size() == 1 ? " recipe · " : " recipes · ").append(consumers.stream().limit(4).map(r -> "`" + r.id() + "`")
                        .collect(Collectors.joining(", "))).append('\n');
    }

    private static final class Pair {
        int forward;
        int reverse;
        int duplicates;
        int conflicts;
        String sample;
    }

    private record Mods(String first, String second) {
        static Mods of(String a, String b) {
            return a.compareTo(b) < 0 ? new Mods(a, b) : new Mods(b, a);
        }
    }

    public static String matrix(RegistrySnapshot live) {
        return matrix(live, null);
    }

    public static String matrix(RegistrySnapshot live, String firstMod, String secondMod) {
        if (firstMod == null || secondMod == null || !firstMod.matches("[a-z0-9_.-]+")
                || !secondMod.matches("[a-z0-9_.-]+") || firstMod.equals(secondMod)) {
            throw new IllegalArgumentException("Expected two different mod IDs");
        }
        return matrix(live, Mods.of(firstMod, secondMod));
    }

    private static String matrix(RegistrySnapshot live, Mods selected) {
        var references = new StringBuilder();
        var duplicates = new StringBuilder();
        var collisions = new StringBuilder();
        var pairs = new TreeMap<Mods, Pair>(Comparator.comparing(Mods::first).thenComparing(Mods::second));
        var index = new TagIndex(live);
        for (var recipe : live.recipes()) {
            String a = ItemNames.namespace(recipe.id());
            var seen = new HashSet<String>();
            for (var ref : recipe.ingredients()) {
                if (!"item".equals(ref.kind())) continue;
                String b = ItemNames.namespace(resourceId(ref.value()));
                if (a.equals(b) || !seen.add(b)) continue;
                Mods key = Mods.of(a, b);
                if (selected != null && !selected.equals(key)) continue;
                if (selected != null) references.append("- `").append(recipe.id()).append("` uses `")
                        .append(ref.value()).append("`\n");
                Pair stats = pairs.computeIfAbsent(key, k -> new Pair());
                if (a.compareTo(b) < 0) stats.forward++;
                else stats.reverse++;
                if (stats.sample == null) stats.sample = recipe.id();
            }
        }
        for (var group : DuplicateNameDetector.detect(live, index)) {
            var mods = group.items().stream().map(DuplicateGroup.Item::modId).distinct().sorted().toList();
            for (int i = 0; i < mods.size(); i++) {
                for (int j = i + 1; j < mods.size(); j++) {
                    Mods key = Mods.of(mods.get(i), mods.get(j));
                    if (selected != null && !selected.equals(key)) continue;
                    if (selected != null) duplicates.append("- `").append(group.id()).append("` · ")
                            .append(group.items().stream().filter(item -> item.modId().equals(key.first())
                                    || item.modId().equals(key.second())).map(item -> "`" + item.id() + "`")
                                    .collect(Collectors.joining(", "))).append('\n');
                    Pair stats = pairs.computeIfAbsent(key, k -> new Pair());
                    stats.duplicates++;
                    if (stats.sample == null) stats.sample = group.id();
                }
            }
        }
        for (var conflict : RecipeCollisionDetector.detect(live, index)) {
            if (conflict.modA().equals(conflict.modB())) continue;
            Mods key = Mods.of(conflict.modA(), conflict.modB());
            if (selected != null && !selected.equals(key)) continue;
            if (selected != null) collisions.append("- `").append(conflict.recipeA()).append("` and `")
                    .append(conflict.recipeB()).append("` · `").append(conflict.conflictingInput())
                    .append("` · ").append(conflict.reason()).append('\n');
            Pair stats = pairs.computeIfAbsent(key, k -> new Pair());
            stats.conflicts++;
            stats.sample = conflict.recipeA() + " / " + conflict.recipeB();
        }
        var out = header("Mod interaction matrix", live).append("""
                Each arrow counts recipes in one namespace that reference at least one item from the other directly.
                Shared tags are excluded from arrow counts. Duplicate groups are candidates for review.
                Recipe IDs can be overridden by datapacks. An absent pair means no evidence in this scan.

                | A | B | A → B | B → A | Duplicate groups | Collisions | Example |
                |---|---|---:|---:|---:|---:|---|
                """);
        pairs.forEach((key, pair) -> out.append("| `").append(key.first()).append("` | `")
                .append(key.second()).append("` | ").append(pair.forward)
                .append(" | ").append(pair.reverse).append(" | ").append(pair.duplicates).append(" | ")
                .append(pair.conflicts).append(" | `").append(pair.sample).append("` |\n"));
        if (selected != null) {
            if (pairs.isEmpty()) out.append("\nNo observed interactions between `").append(selected.first())
                    .append("` and `").append(selected.second()).append("`. Check both namespace IDs.\n");
            if (!collisions.isEmpty()) out.append("\n## Colliding recipes\n\n").append(collisions);
            if (!duplicates.isEmpty()) out.append("\n## Duplicate candidates\n\n").append(duplicates);
            if (!references.isEmpty()) out.append("\n## Example input per recipe\n\n").append(references);
        }
        return out.toString();
    }

    /** Predict a saved plan against the same source snapshot used for export. Never apply or reload here. */
    public static String simulate(RegistrySnapshot live, PatchPlan plan) {
        if (plan == null) throw new IllegalArgumentException("Save a patch draft before simulating it.");
        if (!live.mcVersion().equals(plan.mcVersion()) || !live.loader().equals(plan.loader())) {
            throw new IllegalArgumentException("The draft targets a different loader or Minecraft version.");
        }
        var changes = DatapackExporter.tagChanges(live, plan);
        var conflicts = PlanCollisionChecker.check(live, plan);
        var graph = new Graph(live);
        var after = projectedTags(live, graph.tags, changes);
        var recipes = new HashMap<String, RecipeInfo>();
        live.recipes().forEach(r -> recipes.put(r.id(), r));
        var direct = new TreeSet<String>();
        var affectedOutputs = new TreeSet<String>();
        var removals = new TreeSet<>(plan.recipeRemovals());
        var conversions = new HashMap<String, String>();
        var out = header("Patch simulation", live).append("""
                Predicted from the saved plan and scanned data. No files were applied.
                Scripts, pack priority, runtime conditions and unsupported recipe types can change the result.

                ## New recipe collisions
                """).append("\n").append(conflicts.size()).append(conflicts.size() == 1 ? " new pair" : " new pairs").append(" found in supported recipes.\n\n");
        for (var clash : conflicts) {
            out.append("- `").append(clash.recipeA()).append("` and `").append(clash.recipeB())
                    .append("` both accept `").append(clash.conflictingInput()).append("`. ")
                    .append(clash.reason()).append('\n');
        }
        out.append("\n## Tag changes\n\n");
        changes.values().forEach((tag, values) -> {
            out.append("- `#").append(tag).append("` · ").append(graph.tags.members(tag).size())
                    .append(" → ").append(after.members(tag).size()).append(" members")
                    .append(changes.repairs().contains(tag) ? " · repair with optional entries" : "").append('\n');
            for (var entry : values) {
                String value = selector(entry);
                if (value.startsWith("#") && after.dependsOn(value.substring(1), tag)) {
                    out.append("  - Tag cycle via `").append(value).append("`\n");
                }
                warnMissing(out, after, value);
            }
        });
        out.append("\n## Recipe changes\n\n");
        DatapackExporter.rewriteWarnings(live, plan).forEach(w -> out.append("- ").append(w).append('\n'));
        for (var id : removals) {
            var recipe = recipes.get(id);
            out.append("- Disable `").append(id).append("`");
            if (recipe == null) out.append(" · absent in scan");
            else {
                direct.add(id);
                if (fixed(recipe)) affectedOutputs.add(recipe.resultItem());
            }
            out.append('\n');
        }
        for (var edit : plan.recipeRewrites()) {
            if (removals.contains(edit.recipeId())) continue;
            var recipe = recipes.get(edit.recipeId());
            if (recipe == null || !recipe.rewritable()) continue;
            direct.add(recipe.id());
            if (fixed(recipe)) affectedOutputs.add(recipe.resultItem());
            out.append("- Edit `").append(recipe.id()).append("`");
            if (edit.fluid() != null) {
                var fluid = edit.fluid();
                String unit = RecipeFluids.unit(live.loader(), recipe.type());
                out.append(" · ").append(fluid.label()).append(" · ").append(fluid.from()).append(" ")
                        .append(fluid.originalAmount()).append(" ").append(unit).append(" → ").append(fluid.to())
                        .append(" ").append(fluid.amount()).append(" ").append(unit);
            }
            if (edit.slotIndex() != null) out.append(" · slot ").append(edit.slotIndex() + 1);
            if (edit.hasInput()) {
                String from = edit.fromItem() == null || edit.fromItem().isBlank() ? "empty slot" : edit.fromItem();
                out.append(" · `").append(from).append("` → `").append(edit.replacement()).append("`");
            }
            if (edit.outputCountOverride() != null) {
                out.append(" · output ").append(recipe.resultCount()).append(" → ").append(edit.outputCountOverride());
            }
            out.append('\n');
            if (edit.hasInput()) warnMissing(out, after, selector(edit.replacement()));
        }
        for (var conversion : plan.customConversions()) {
            String id = resourceId(conversion.id());
            var original = recipes.get(id);
            direct.add(id);
            conversions.put(id, conversion.outputItem());
            affectedOutputs.add(conversion.outputItem());
            out.append("- Convert `").append(conversion.inputItem()).append("` → ").append(conversion.outputCount())
                    .append(" × `").append(conversion.outputItem()).append("` via `").append(id).append("`");
            if (original != null) {
                out.append(" · replaces existing recipe");
                if (fixed(original)) affectedOutputs.add(original.resultItem());
            }
            out.append('\n');
            warnMissing(out, after, conversion.inputItem());
            warnMissing(out, after, conversion.outputItem());
        }
        out.append("\n## Possible progression effects\n\n").append(LIMITS);
        var added = new HashSet<>(conversions.values());
        for (String item : affectedOutputs) {
            if (!added.contains(item) && graph.producers.getOrDefault(item, List.of()).stream()
                    .allMatch(r -> removals.contains(r.id()) || conversions.containsKey(r.id()))) {
                out.append("- Last fixed recipe for `").append(item).append("` removed.\n");
            }
        }
        var replaced = new HashSet<>(removals);
        replaced.addAll(conversions.keySet());
        var fluids = new FluidRoutes(graph, plan, direct, replaced);
        for (String id : fluids.affected) {
            if (!fluids.remaining.contains(id)) {
                out.append("- Last visible recipe for fluid `").append(id).append("` removed.\n");
            }
        }
        appendDownstream(out, graph, after, direct, affectedOutputs, fluids);
        return out.toString();
    }

    private static void warnMissing(StringBuilder out, TagIndex index, String value) {
        if (value.startsWith("#")) {
            if (index.members(value).isEmpty()) out.append("  - Unresolved or empty `").append(value).append("`\n");
        } else if (!index.itemIds().isEmpty() && !index.itemIds().contains(value)) {
            out.append("  - Missing item `").append(value).append("`\n");
        }
    }

    private static TagIndex projectedTags(RegistrySnapshot live, TagIndex before, DatapackExporter.TagChanges changes) {
        if (changes.values().isEmpty()) return before;
        var tags = new HashMap<>(live.tags());
        changes.values().forEach((id, values) -> {
            var members = new LinkedHashSet<String>();
            if (!changes.repairs().contains(id)) members.addAll(tags.getOrDefault(id, List.of()));
            for (String value : values) {
                String key = selector(value);
                if (key.startsWith("#") || before.itemIds().isEmpty() || before.itemIds().contains(key)) members.add(key);
            }
            tags.put(id, List.copyOf(members));
        });
        return new TagIndex(new RegistrySnapshot(live.mcVersion(), live.loader(), live.tagNamespace(),
                live.generatedAt(), live.mods(), live.items(), tags, List.of()));
    }

    /** Keep fluid IDs and tags separate even when their spelling matches an item or item tag. */
    private record Route(String selector, boolean fluid) {}

    private static final class FluidRoutes {
        final Map<String, List<RecipeInfo>> consumers = new HashMap<>();
        final Map<String, List<String>> outputs = new HashMap<>();
        final Map<String, Set<String>> tagsByMember = new HashMap<>();
        final Set<String> affected = new TreeSet<>();
        final Set<String> remaining = new HashSet<>();

        FluidRoutes(Graph graph, PatchPlan plan, Set<String> direct, Set<String> replaced) {
            // A recipe can keep making the same fluid in another result slot.
            var targets = new HashMap<String, Map<Integer, String>>();
            for (var edit : plan.recipeRewrites()) {
                var fluid = edit.fluid();
                if (fluid != null && fluid.output()) {
                    targets.computeIfAbsent(edit.recipeId(), k -> new HashMap<>()).put(fluid.slot(), fluid.to());
                }
            }
            for (var recipe : graph.snapshot.recipes()) {
                String id = recipe.id();
                for (var stack : graph.conditions.fluids(recipe)) {
                    String selector = stack.selector();
                    if (!stack.output()) {
                        consumers.computeIfAbsent(selector, k -> new ArrayList<>()).add(recipe);
                    } else if (!selector.startsWith("#")) {
                        outputs.computeIfAbsent(id, k -> new ArrayList<>()).add(selector);
                        if (direct.contains(id)) affected.add(selector);
                        if (replaced.contains(id)) continue;
                        String next = targets.getOrDefault(id, Map.of()).getOrDefault(stack.slot(), selector);
                        remaining.add(next);
                        if (direct.contains(id)) affected.add(next);
                    }
                }
            }
            for (String key : consumers.keySet()) {
                for (String member : graph.snapshot.fluids().members(key)) {
                    tagsByMember.computeIfAbsent(member, k -> new TreeSet<>()).add(key);
                }
            }
        }
    }

    /** Follow each consumed selector once. A recipe with several affected inputs counts only once. */
    private static void appendDownstream(StringBuilder out, Graph graph, TagIndex after, Set<String> direct,
                                         Set<String> affectedOutputs, FluidRoutes fluids) {
        var queue = new ArrayDeque<Route>();
        var seen = new HashSet<Route>();
        var dependent = new TreeMap<String, Route>();
        for (var selector : graph.consumers.keySet()) {
            if (selector.startsWith("#") && !graph.tags.members(selector).equals(after.members(selector))) {
                queue.add(new Route(selector, false));
            }
        }
        affectedOutputs.forEach(id -> queue.add(new Route(id, false)));
        fluids.affected.forEach(id -> queue.add(new Route(id, true)));
        while (!queue.isEmpty()) {
            Route route = queue.removeFirst();
            if (!seen.add(route)) continue;
            String key = route.selector();
            if (!key.startsWith("#")) {
                if (route.fluid()) {
                    for (String tag : fluids.tagsByMember.getOrDefault(key, Set.of())) queue.add(new Route(tag, true));
                } else {
                    for (String tag : after.tags(key)) queue.add(new Route("#" + tag, false));
                }
            }
            var consumers = route.fluid() ? fluids.consumers : graph.consumers;
            for (var recipe : consumers.getOrDefault(key, List.of())) {
                if (direct.contains(recipe.id()) || dependent.putIfAbsent(recipe.id(), route) != null) continue;
                if (fixed(recipe)) queue.add(new Route(recipe.resultItem(), false));
                for (String fluid : fluids.outputs.getOrDefault(recipe.id(), List.of())) queue.add(new Route(fluid, true));
            }
        }
        out.append("\n").append(direct.size()).append(direct.size() == 1 ? " direct recipe change" : " direct recipe changes")
                .append(" · ").append(dependent.size()).append(dependent.size() == 1 ? " other recipe" : " other recipes")
                .append(" on possible downstream routes. A reference does not prove a recipe will break.\n\n");
        dependent.entrySet().stream().limit(100).forEach(entry -> out.append("- `").append(entry.getKey())
                .append(entry.getValue().fluid() ? "` via fluid `" : "` via `")
                .append(entry.getValue().selector()).append("`\n"));
        if (dependent.size() > 100) out.append("\nShowing the first 100 dependent recipes.\n");
    }
}
