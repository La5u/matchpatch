package dev.lasu.matchpatch.core.ui;

import dev.lasu.matchpatch.core.analyze.BrokenTagFinding;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.net.UiSyncPayload.RecipeGridInfo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Index live evidence once per screen payload. No issue here authorizes changing a recipe. */
final class DiagnosticIndex {
    enum Kind { RECIPE, TAG, ITEM, PACK, LOG, FLUID }
    record Row(Kind kind, String id, String hint) {}
    private final OpenUiPayload payload;
    private final UiHost host;
    private final Map<String, RecipeGridInfo> recipes = new LinkedHashMap<>();
    private final Map<String, List<String>> uses = new HashMap<>();
    private final Map<String, List<String>> makers = new HashMap<>();
    private final Map<String, Set<String>> fluidUses = new HashMap<>();
    private final Map<String, Set<String>> fluidMakers = new HashMap<>();
    private final Map<String, BrokenTagFinding> findings = new HashMap<>();
    private final Map<String, List<String>> collisions = new HashMap<>();
    private final Set<String> tags = new TreeSet<>();
    private final Set<String> items;
    private final List<Row> rows = new ArrayList<>();

    DiagnosticIndex(OpenUiPayload payload, UiHost host) {
        this.payload = payload;
        this.host = host;
        items = new HashSet<>(host.allItemIds());
        var evidence = payload.diagnostics();
        tags.addAll(host.allTagIds());
        tags.addAll(evidence.nestedTags().keySet());
        tags.addAll(evidence.brokenTags().keySet());
        payload.report().brokenTags().forEach(f -> {
            String tag = StagedChanges.plainTag(f.tag());
            findings.put(tag, f);
            tags.add(tag);
        });
        payload.report().recipeCollisions().forEach(c -> {
            collisions.computeIfAbsent(c.recipeA(), k -> new ArrayList<>()).add(c.recipeB());
            collisions.computeIfAbsent(c.recipeB(), k -> new ArrayList<>()).add(c.recipeA());
        });
        Set<String> removed = payload.applyState().plan() == null ? Set.of()
                : new HashSet<>(payload.applyState().plan().recipeRemovals());
        var catalog = evidence.fluids();
        var fluids = new TreeSet<>(catalog.buckets().keySet());
        fluids.remove("minecraft:empty");
        catalog.tags().keySet().forEach(tag -> fluids.add("#" + tag));
        for (var original : payload.recipeGrids()) {
            String id = original.recipeId();
            if (removed.contains(id)) continue;
            var grid = evidence.liveEdits().getOrDefault(id, original);
            recipes.put(id, grid);
            String output = grid.outputItemId();
            if (output != null && !output.equals("minecraft:air")) makers.computeIfAbsent(output, k -> new ArrayList<>()).add(id);
            for (var fluid : grid.fluids()) {
                String selector = fluid.selector();
                fluids.add(selector);
                var index = fluid.output() ? fluidMakers : fluidUses;
                index.computeIfAbsent(selector, k -> new TreeSet<>()).add(id);
                if (!fluid.output() && selector.startsWith("#")) {
                    for (String member : catalog.tags().getOrDefault(selector.substring(1), List.of())) {
                        fluidUses.computeIfAbsent(member, k -> new TreeSet<>()).add(id);
                    }
                }
            }
            var seen = new HashSet<String>();
            for (var slot : grid.slots3x3()) for (String value : slot) {
                if (value.startsWith("#")) tags.add(value.substring(1));
                if (seen.add(value)) uses.computeIfAbsent(value, k -> new ArrayList<>()).add(id);
            }
        }
        for (String tag : tags) {
            var finding = findings.get(tag);
            if (finding != null || evidence.brokenTags().containsKey(tag)) {
                rows.add(new Row(Kind.TAG, "#" + tag, finding == null ? "Broken references" : issue(finding.issueKind())));
            }
        }
        for (String line : evidence.messages()) rows.add(new Row(Kind.LOG, line, "Load evidence"));
        for (String id : evidence.skippedRecipes()) rows.add(new Row(Kind.LOG, id, "Scanner skipped recipe"));
        evidence.overrides().forEach((id, stack) -> rows.add(new Row(Kind.PACK, id, stack.size() + " pack layers")));
        recipes.forEach((id, grid) -> rows.add(new Row(Kind.RECIPE, id, recipeHint(id, grid))));
        for (String tag : tags) {
            if (!findings.containsKey(tag) && !evidence.brokenTags().containsKey(tag)) {
                rows.add(new Row(Kind.TAG, "#" + tag, "Item tag"));
            }
        }
        for (String id : new TreeSet<>(items)) {
            int count = makers.getOrDefault(id, List.of()).size();
            rows.add(new Row(Kind.ITEM, id, count == 0 ? "No recipe makes it" : "Made by " + recipes(count)));
        }
        for (String selector : fluids) {
            int count = fluidUses.getOrDefault(selector, Set.of()).size();
            String hint = catalog.available() && !catalog.contains(selector) ? "No registered match"
                    : (selector.startsWith("#") ? "Tag · " : "") + "Used by " + recipes(count);
            rows.add(new Row(Kind.FLUID, selector, hint));
        }
    }

    private static String recipes(int count) {
        return count + (count == 1 ? " recipe" : " recipes");
    }

    private static String items(int count) {
        return count + (count == 1 ? " item" : " items");
    }

    private static String issue(String kind) {
        String words = kind.replace('_', ' ');
        return words.isEmpty() ? words : Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    private String recipeHint(String id, RecipeGridInfo grid) {
        String count = grid.outputCount() > 1 ? grid.outputCount() + "x " : "";
        if (grid.primaryFluid() != null) return grid.primaryFluid().describe(payload.report().loader(), grid.recipeType());
        if (grid.outputItemId() == null || grid.outputItemId().equals("minecraft:air")) return "Dynamic output";
        if (makesItsName(id, grid)) {
            String type = grid.recipeType();
            int colon = type.indexOf(':');
            String path = colon >= 0 ? type.substring(colon + 1) : type;
            return count + path.replace('_', ' ');
        }
        return count + grid.outputItemId();
    }

    /** "mod:cooking/stew" that makes "mod:stew": show its type, not the same name again. */
    private static boolean makesItsName(String id, RecipeGridInfo grid) {
        return (id.substring(0, id.indexOf(':') + 1)
                + id.substring(Math.max(id.indexOf(':'), id.lastIndexOf('/')) + 1)).equals(grid.outputItemId());
    }

    List<Row> search(String query, Kind filter) {
        String q = query.strip().toLowerCase(Locale.ROOT);
        if (filter == null && q.isEmpty()) return rows;
        var matches = new ArrayList<Row>();
        for (Row row : rows) {
            if (filter != null && row.kind() != filter) continue;
            if (q.isEmpty() || row.id().toLowerCase(Locale.ROOT).contains(q)
                    || row.hint().toLowerCase(Locale.ROOT).contains(q)
                    || row.kind() == Kind.RECIPE && matchesFluid(recipes.get(row.id()), q)) matches.add(row);
        }
        if (!q.isEmpty()) matches.sort(Comparator.comparingInt(r -> r.id().equals(q) ? 0 : r.id().equals("#" + q) ? 1 : 2));
        return matches;
    }

    private static boolean matchesFluid(RecipeGridInfo grid, String query) {
        for (var stack : grid.fluids()) {
            if (stack.selector().contains(query) || query.equals("fluid")) return true;
        }
        return false;
    }

    boolean hasFluidRecipes(Row row) {
        return row != null && row.kind() == Kind.FLUID
                && (fluidUses.containsKey(row.id()) || fluidMakers.containsKey(row.id()));
    }

    BrokenTagFinding bridge(Row row) {
        if (row == null || row.kind() != Kind.TAG) return null;
        var f = findings.get(row.id().substring(1));
        return f == null || f.suggestedBridgeTag() == null ? null : f;
    }

    /** Evidence for the selected row. The row itself already shows its ID. */
    List<String> details(Row row) {
        var lines = new ArrayList<String>();
        String id = row.id();
        switch (row.kind()) {
            case RECIPE, PACK -> {
                var stack = payload.diagnostics().overrides().get(id);
                if (stack != null) {
                    lines.add("Resource order, low to high");
                    for (int i = 0; i < stack.size(); i++) lines.add((i + 1) + ". " + stack.get(i));
                    lines.add("Scripts and conditions can change the live result.");
                }
                var grid = recipes.get(id);
                if (grid == null) {
                    lines.add("No live grid. Check conditions, removals and logs.");
                    break;
                }
                boolean sameName = makesItsName(id, grid);
                if (!sameName || row.kind() == Kind.PACK) lines.add(grid.recipeType());
                if (grid.missingSource()) lines.add("No recipe JSON. Check the mod or script that adds it.");
                if (grid.inferredOutput()) lines.add("Result shown from recipe JSON. Count is read only.");
                if (grid.primaryFluid() == null) {
                    lines.add(grid.outputItemId() == null || grid.outputItemId().equals("minecraft:air")
                            ? "Dynamic or unknown result" : "Makes " + grid.outputCount() + " x "
                            + (sameName ? host.itemDisplayName(grid.outputItemId()) : grid.outputItemId()));
                }
                for (String other : collisions.getOrDefault(id, List.of())) lines.add("Overlaps " + other);
                int inputs = 0;
                for (var fluid : grid.fluids()) {
                    if (!fluid.output()) inputs++;
                    lines.add((fluid.output() ? "Fluid output " : "Fluid input ")
                            + fluid.describe(payload.report().loader(), grid.recipeType()));
                    var catalog = payload.diagnostics().fluids();
                    if (catalog.available() && !catalog.contains(fluid.selector())) lines.add("No registered fluid matches.");
                }
                for (int i = 0; i < grid.slots3x3().size(); i++) {
                    var slot = grid.slots3x3().get(i);
                    if (slot.isEmpty()) continue;
                    inputs++;
                    int first = i + 1;
                    while (i + 1 < grid.slots3x3().size() && grid.slots3x3().get(i + 1).equals(slot)) i++;
                    String name = first == i + 1 ? "lot " + first : "lots " + first + "-" + (i + 1);
                    boolean available = false;
                    var alternatives = new ArrayList<String>();
                    for (String entry : slot) {
                        if (entry.startsWith("#")) {
                            int count = host.tagItemIds(entry.substring(1)).size();
                            alternatives.add(entry + " (" + items(count) + ")");
                            available |= count > 0;
                        } else {
                            alternatives.add(entry);
                            available |= items.contains(entry);
                        }
                    }
                    int amount = grid.inputCount(first - 1);
                    lines.add("S" + name + " • " + (amount > 1 ? amount + "x " : "") + String.join(" or ", alternatives));
                    if (!available) lines.add("No registered match for s" + name + ". Inspect its inputs.");
                }
                if (inputs == 0) lines.add("No visible inputs. This may be a special recipe.");
                if (!String.valueOf(grid.recipeType()).startsWith("minecraft:")) {
                    lines.add("Grid evidence only. Machine rules and hidden inputs may differ.");
                }
            }
            case TAG -> {
                String tag = id.substring(1);
                var members = host.tagItemIds(tag);
                lines.add(members.size() + " resolved " + (members.size() == 1 ? "item" : "items"));
                var f = findings.get(tag);
                if (f != null) lines.add(f.reason());
                if (bridge(row) != null) lines.add("Suggested bridge " + f.suggestedBridgeTag() + " (" + items(f.bridgeMemberCount()) + ")");
                for (String child : payload.diagnostics().nestedTags().getOrDefault(tag, List.of())) lines.add("Declared " + child);
                for (String ref : payload.diagnostics().brokenTags().getOrDefault(tag, List.of())) {
                    if (ref.startsWith("#") ? !tags.contains(ref.substring(1)) : !items.contains(ref)) lines.add("Check reference " + ref);
                }
                lines.addAll(members);
                lines.add("Used by " + recipes(uses.getOrDefault(id, List.of()).size()));
                lines.addAll(uses.getOrDefault(id, List.of()));
            }
            case ITEM -> {
                lines.add("/mp trace " + id);
                if (!makers.containsKey(id)) lines.add("No fixed recipe output. Check loot, mining, trades and machines.");
                for (String producer : makers.getOrDefault(id, List.of())) lines.add("Made by " + producer);
                for (String consumer : uses.getOrDefault(id, List.of())) lines.add("Direct input of " + consumer);
            }
            case FLUID -> {
                var catalog = payload.diagnostics().fluids();
                if (!catalog.available()) lines.add("Fluid registry unavailable in this scan.");
                else if (!catalog.contains(id)) lines.add("No registered fluid matches.");
                else if (id.startsWith("#")) {
                    var members = catalog.tags().get(id.substring(1));
                    lines.add(members.size() + (members.size() == 1 ? " fluid" : " fluids"));
                    lines.addAll(members);
                }
                for (String producer : fluidMakers.getOrDefault(id, Set.of())) lines.add("Made by " + producer);
                for (String consumer : fluidUses.getOrDefault(id, Set.of())) lines.add("Used by " + consumer);
            }
            case LOG -> {
                // Log lines are often longer than their row.
                lines.add(id);
                lines.add("Check the original server log. A past error may already be resolved.");
            }
        }
        return lines;
    }
}
