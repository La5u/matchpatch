package dev.lasu.matchpatch.fabric;

import dev.lasu.matchpatch.core.analyze.AuditReport;
import dev.lasu.matchpatch.core.analyze.BrokenTagFinding;
import dev.lasu.matchpatch.core.analyze.DuplicateGroup;
import dev.lasu.matchpatch.core.analyze.HardcodedRecipeFinding;
import dev.lasu.matchpatch.core.analyze.PackDiagnostics;
import dev.lasu.matchpatch.core.analyze.RecipeCollisionFinding;
import dev.lasu.matchpatch.core.analyze.Summary;
import dev.lasu.matchpatch.core.analyze.UntaggedFinding;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** Pure read-only in-game diagnostic formatter for Fabric 26.2. Performs no disk writes. */
final class ReadOnlyDiagnostics {
    static final int MAX_CHAT_CHARS = 3500;
    private static final String TRUNCATED_SUFFIX = "\n... (output truncated for chat)";
    private static final int MAX_CHAT_LINES = 36;
    private static final int MAX_SAMPLE_ITEMS = 8;
    private static final int MAX_CONFLICTS = 15;

    private ReadOnlyDiagnostics() {}

    static String status(RegistrySnapshot snapshot, AuditReport report, long scanMs, boolean fresh) {
        Summary s = report.summary();
        var lines = new ArrayList<String>();
        lines.add("Match & Patch 26.2 (read-only): scanned %d mods, %d items, %d recipes%s."
                .formatted(s.modsScanned(), s.itemsScanned(), s.recipesScanned(),
                        fresh ? " in " + scanMs + " ms" : " (cached)"));
        lines.add("%d untagged items, %d hardcoded recipes, %d duplicate groups, %d wood gaps, %d collisions, %d broken tags."
                .formatted(s.untaggedCount(), s.hardcodedRecipeCount(), s.duplicateGroupCount(),
                        s.woodGapCount(), s.collisionCount(), s.brokenTagCount()));
        lines.add("Health score %d/100. Skipped recipes: %d, warnings: %d."
                .formatted(s.healthScore(), snapshot.skippedRecipes().size(), report.warnings().size()));
        if (!report.warnings().isEmpty()) {
            int shown = Math.min(3, report.warnings().size());
            for (int i = 0; i < shown; i++) {
                lines.add("Warning: " + report.warnings().get(i));
            }
            if (report.warnings().size() > shown) {
                lines.add("... and " + (report.warnings().size() - shown) + " more warnings (see server log).");
            }
        }
        lines.add("Commands: /mp scan | diagnose <recipe|item|#tag> | trace <item|#tag> | sources | matrix [modA modB] | conflicts [filter]");
        return capLines(lines);
    }

    static String diagnose(RegistrySnapshot snapshot, AuditReport report,
                           Map<String, List<String>> overrides, String rawTarget) {
        String target = rawTarget == null ? "" : rawTarget.strip();
        if (target.isEmpty()) {
            return "Usage: /mp diagnose <recipe|item|#tag>";
        }
        if (target.startsWith("#")) {
            return diagnoseTag(snapshot, report, qualify(target.substring(1)));
        }
        String id = qualify(target);
        RecipeInfo recipe = findRecipe(snapshot, id);
        ItemInfo item = findItem(snapshot, id);
        boolean skipped = snapshot.skippedRecipes().contains(id);
        List<String> overrideStack = overrides.get(id);

        var lines = new ArrayList<String>();
        if (recipe != null || skipped || overrideStack != null) {
            appendRecipeDetails(lines, snapshot, report, overrideStack, id, recipe, skipped);
        }
        if (item != null) {
            if (!lines.isEmpty()) lines.add("");
            appendItemDetails(lines, snapshot, report, item);
        }
        if (!lines.isEmpty()) {
            return capLines(lines);
        }
        return suggestMatches(snapshot, overrides, target);
    }

    static String trace(RegistrySnapshot snapshot, String target) {
        return formatMarkdownForChat(PackDiagnostics.trace(snapshot, target == null ? "" : target.strip()));
    }

    static String sources(RegistrySnapshot snapshot) {
        return formatMarkdownForChat(PackDiagnostics.sources(snapshot));
    }

    static String matrix(RegistrySnapshot snapshot, String args) {
        String trimmed = args == null ? "" : args.strip();
        String md;
        if (trimmed.isEmpty()) {
            md = PackDiagnostics.matrix(snapshot);
        } else {
            String[] parts = trimmed.split("\\s+");
            if (parts.length != 2) {
                throw new IllegalArgumentException("Expected /mp matrix or /mp matrix <modA> <modB>");
            }
            md = PackDiagnostics.matrix(snapshot, parts[0], parts[1]);
        }
        return formatMarkdownForChat(md);
    }

    static String conflicts(AuditReport report, String filter) {
        String q = filter == null ? "" : filter.strip().toLowerCase(Locale.ROOT);
        List<RecipeCollisionFinding> matches = report.recipeCollisions().stream()
                .filter(c -> q.isEmpty()
                        || containsIgnoreCase(c.recipeA(), q)
                        || containsIgnoreCase(c.recipeB(), q)
                        || containsIgnoreCase(c.modA(), q)
                        || containsIgnoreCase(c.modB(), q)
                        || containsIgnoreCase(c.resultA(), q)
                        || containsIgnoreCase(c.resultB(), q)
                        || containsIgnoreCase(c.conflictingInput(), q))
                .toList();
        if (matches.isEmpty()) {
            return capResponse(q.isEmpty()
                    ? "No recipe collisions detected in supported recipes."
                    : "No recipe collisions matching '" + filter.strip() + "'.");
        }
        var lines = new ArrayList<String>();
        lines.add("Recipe collisions" + (q.isEmpty() ? "" : " matching '" + filter.strip() + "'")
                + ": " + matches.size() + " pair" + (matches.size() == 1 ? "" : "s"));
        int shown = Math.min(MAX_CONFLICTS, matches.size());
        for (int i = 0; i < shown; i++) {
            var c = matches.get(i);
            lines.add("- " + c.recipeA() + " (" + c.resultA() + ") vs " + c.recipeB() + " (" + c.resultB() + ")"
                    + " [" + c.recipeType() + "] on " + c.conflictingInput());
        }
        if (matches.size() > shown) {
            lines.add("... " + (matches.size() - shown) + " more collisions. Narrow with /mp conflicts <mod|item>.");
        }
        return capLines(lines);
    }

    private static String diagnoseTag(RegistrySnapshot snapshot, AuditReport report, String tag) {
        var lines = new ArrayList<String>();
        lines.add("Tag #" + tag);
        var memberSet = new TreeSet<>(snapshot.tags().getOrDefault(tag, List.of()));
        for (ItemInfo item : snapshot.items()) {
            if (item.tags().contains(tag)) {
                memberSet.add(item.id());
            }
        }
        var members = new ArrayList<>(memberSet);
        lines.add("Resolved items: " + members.size());
        BrokenTagFinding brokenFinding = report.brokenTags().stream()
                .filter(f -> stripHash(f.tag()).equals(tag))
                .findFirst().orElse(null);
        if (brokenFinding != null) {
            lines.add("Issue (" + brokenFinding.issueKind() + "): " + brokenFinding.reason());
            if (brokenFinding.suggestedBridgeTag() != null) {
                lines.add("Suggested bridge: " + brokenFinding.suggestedBridgeTag()
                        + " (" + brokenFinding.bridgeMemberCount() + " items)");
            }
        }
        List<String> brokenRefs = snapshot.brokenTags().getOrDefault(tag, List.of());
        if (!brokenRefs.isEmpty()) {
            lines.add("Broken tag declarations: " + limitList(brokenRefs, MAX_SAMPLE_ITEMS));
        }
        List<String> nested = snapshot.nestedTags().getOrDefault(tag, List.of());
        if (!nested.isEmpty()) {
            lines.add("Nested tag refs: " + limitList(nested, MAX_SAMPLE_ITEMS));
        }
        if (!members.isEmpty()) {
            lines.add("Members: " + limitList(members, 12));
        }
        List<String> consumers = snapshot.recipes().stream()
                .filter(r -> r.ingredients().stream().anyMatch(ref -> "tag".equals(ref.kind())
                        && stripHash(ref.value()).equals(tag)))
                .map(RecipeInfo::id)
                .toList();
        lines.add("Used by " + consumers.size() + " recipe" + (consumers.size() == 1 ? "" : "s")
                + (consumers.isEmpty() ? "" : ": " + limitList(consumers, MAX_SAMPLE_ITEMS)));
        return capLines(lines);
    }

    private static void appendRecipeDetails(List<String> lines, RegistrySnapshot snapshot, AuditReport report,
                                            List<String> overrideStack, String id, RecipeInfo recipe, boolean skipped) {
        lines.add("Recipe " + id);
        if (skipped) {
            lines.add("Status: skipped during scan (unserializable or unknown serializer). Check server log.");
        }
        if (overrideStack != null && !overrideStack.isEmpty()) {
            lines.add("Pack layers (low -> high): " + String.join(" -> ", overrideStack));
        }
        if (recipe == null) {
            lines.add("Not active in live RecipeManager (may be disabled by conditions or skipped).");
            return;
        }
        lines.add("Type: " + recipe.type() + (recipe.rewritable() ? " (has pack JSON)" : " (runtime/no pack JSON)"));
        boolean fixed = recipe.resultItem() != null && !"minecraft:air".equals(recipe.resultItem()) && recipe.resultCount() > 0;
        lines.add(fixed ? "Result: " + recipe.resultCount() + " x " + recipe.resultItem()
                : "Result: dynamic or non-fixed output");
        var fluids = RecipeFluids.read(recipe);
        for (var fluid : fluids) {
            lines.add((fluid.output() ? "Fluid output " : "Fluid input ") + fluid.describe(snapshot.loader(), recipe.type())
                    + (snapshot.fluids().available() && !snapshot.fluids().contains(fluid.selector()) ? " (unresolved)" : ""));
        }
        if (recipe.ingredients().isEmpty()) {
            if (fluids.isEmpty()) lines.add("Ingredients: none visible (special or custom recipe)");
        } else {
            var counts = new LinkedHashMap<String, Integer>();
            for (IngredientRef ref : recipe.ingredients()) {
                String label = switch (ref.kind()) {
                    case "tag" -> "#" + stripHash(ref.value());
                    case "item" -> qualify(ref.value());
                    default -> ref.kind() + ":" + ref.value();
                };
                counts.merge(label, Math.max(1, ref.count()), Integer::sum);
            }
            lines.add("Ingredients: " + counts.entrySet().stream()
                    .map(e -> e.getValue() > 1 ? e.getValue() + "x " + e.getKey() : e.getKey())
                    .collect(Collectors.joining(", ")));
        }
        List<RecipeCollisionFinding> collisions = report.recipeCollisions().stream()
                .filter(c -> c.recipeA().equals(id) || c.recipeB().equals(id))
                .toList();
        for (var c : collisions) {
            String other = c.recipeA().equals(id) ? c.recipeB() : c.recipeA();
            lines.add("Collision with " + other + " on " + c.conflictingInput());
        }
        List<HardcodedRecipeFinding> hardcoded = report.hardcodedRecipes().stream()
                .filter(h -> h.recipeId().equals(id))
                .toList();
        for (var h : hardcoded) {
            lines.add("Hardcoded input " + h.hardcodedItem() + " -> consider " + h.suggestedTag()
                    + " (" + Math.round(100 * h.confidence()) + "%)");
        }
    }

    private static void appendItemDetails(List<String> lines, RegistrySnapshot snapshot, AuditReport report, ItemInfo item) {
        lines.add("Item " + item.id() + " (" + item.displayName() + ")");
        lines.add("Max stack: " + item.maxStackSize()
                + (item.isBlockItem() ? ", block" : "")
                + (item.isFood() ? ", food (" + item.nutrition() + " nutrition)" : ""));
        lines.add("Tags (" + item.tags().size() + "): "
                + (item.tags().isEmpty() ? "none" : limitList(item.tags().stream().map(t -> "#" + t).toList(), 10)));
        List<String> producers = snapshot.recipes().stream()
                .filter(r -> item.id().equals(r.resultItem()) && r.resultCount() > 0)
                .map(RecipeInfo::id)
                .toList();
        lines.add("Produced by " + producers.size() + " fixed recipe" + (producers.size() == 1 ? "" : "s")
                + (producers.isEmpty() ? " (check loot/mining/trades/dynamic)" : ": " + limitList(producers, MAX_SAMPLE_ITEMS)));
        List<String> consumers = snapshot.recipes().stream()
                .filter(r -> r.ingredients().stream().anyMatch(ref -> "item".equals(ref.kind())
                        && qualify(ref.value()).equals(item.id())))
                .map(RecipeInfo::id)
                .toList();
        lines.add("Direct input of " + consumers.size() + " recipe" + (consumers.size() == 1 ? "" : "s")
                + (consumers.isEmpty() ? "" : ": " + limitList(consumers, MAX_SAMPLE_ITEMS)));
        for (UntaggedFinding u : report.untaggedLookalikes()) {
            if (item.id().equals(u.itemId())) {
                lines.add("Untagged lookalike -> suggested #" + stripHash(u.suggestedTag())
                        + " (" + Math.round(100 * u.confidence()) + "%)");
            }
        }
        for (DuplicateGroup g : report.duplicateGroups()) {
            if (g.items().stream().anyMatch(i -> item.id().equals(i.id()))) {
                lines.add("Duplicate group '" + g.normalizedName() + "': "
                        + g.items().stream().map(DuplicateGroup.Item::id).collect(Collectors.joining(", ")));
            }
        }
    }

    private static String suggestMatches(RegistrySnapshot snapshot, Map<String, List<String>> overrides, String query) {
        String q = query.toLowerCase(Locale.ROOT);
        var suggestions = new TreeSet<String>();
        snapshot.recipes().stream().map(RecipeInfo::id).filter(id -> id.toLowerCase(Locale.ROOT).contains(q))
                .limit(5).forEach(id -> suggestions.add("recipe " + id));
        snapshot.items().stream().map(ItemInfo::id).filter(id -> id.toLowerCase(Locale.ROOT).contains(q))
                .limit(5).forEach(id -> suggestions.add("item " + id));
        snapshot.tags().keySet().stream().filter(id -> id.toLowerCase(Locale.ROOT).contains(q))
                .limit(5).forEach(id -> suggestions.add("#" + id));
        overrides.keySet().stream().filter(id -> id.toLowerCase(Locale.ROOT).contains(q))
                .limit(3).forEach(id -> suggestions.add("recipe " + id));
        if (suggestions.isEmpty()) {
            return capResponse("No recipe, item, or #tag found for '" + query + "'.");
        }
        return capResponse("No exact match for '" + query + "'. Similar:\n- "
                + String.join("\n- ", suggestions.stream().limit(10).toList()));
    }

    private static String formatMarkdownForChat(String markdown) {
        var lines = new ArrayList<String>();
        for (String raw : markdown.split("\n")) {
            String line = raw.replace("`", "");
            if (line.startsWith("# ")) {
                line = line.substring(2);
            } else if (line.startsWith("## ")) {
                line = "[" + line.substring(3) + "]";
            } else if (line.isBlank() || line.startsWith("|---")) {
                continue;
            }
            lines.add(line);
        }
        return capLines(lines);
    }

    static String capResponse(String text) {
        if (text == null || text.length() <= MAX_CHAT_CHARS) {
            return text == null ? "" : text;
        }
        int budget = MAX_CHAT_CHARS - TRUNCATED_SUFFIX.length();
        if (budget <= 0) {
            return text.substring(0, MAX_CHAT_CHARS);
        }
        int cut = text.lastIndexOf('\n', budget);
        if (cut < budget / 2) {
            cut = budget;
        }
        if (cut > 0 && Character.isHighSurrogate(text.charAt(cut - 1))) {
            cut--;
        }
        return text.substring(0, cut) + TRUNCATED_SUFFIX;
    }

    private static String capLines(List<String> lines) {
        if (lines.size() <= MAX_CHAT_LINES) {
            return capResponse(String.join("\n", lines));
        }
        var shown = new ArrayList<>(lines.subList(0, MAX_CHAT_LINES));
        shown.add("... (" + (lines.size() - MAX_CHAT_LINES) + " more lines omitted)");
        return capResponse(String.join("\n", shown));
    }

    private static RecipeInfo findRecipe(RegistrySnapshot snapshot, String id) {
        for (RecipeInfo recipe : snapshot.recipes()) {
            if (recipe.id().equals(id)) return recipe;
        }
        return null;
    }

    private static ItemInfo findItem(RegistrySnapshot snapshot, String id) {
        for (ItemInfo item : snapshot.items()) {
            if (item.id().equals(id)) return item;
        }
        return null;
    }

    private static String qualify(String id) {
        return id.indexOf(':') < 0 ? "minecraft:" + id : id;
    }

    private static String stripHash(String tag) {
        return tag != null && tag.startsWith("#") ? tag.substring(1) : tag;
    }

    private static boolean containsIgnoreCase(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String limitList(List<String> items, int max) {
        if (items.size() <= max) {
            return String.join(", ", items);
        }
        return String.join(", ", items.subList(0, max)) + " (+" + (items.size() - max) + " more)";
    }
}
