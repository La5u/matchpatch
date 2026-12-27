package dev.lasu.matchpatch.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeJsonIngredients;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static dev.lasu.matchpatch.core.analyze.RecipeConditions.resourceId;
import static dev.lasu.matchpatch.core.analyze.RecipeConditions.string;

public final class RecipeCollisionDetector {
    private static final String SHAPED = "minecraft:crafting_shaped";
    private static final String SHAPELESS = "minecraft:crafting_shapeless";
    private static final String CRAFTING = "minecraft:crafting";
    private static final Set<String> COOKING = Set.of(
            "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking");
    private static final Set<String> PROCESSING_FIELDS = Set.of("type", "ingredients", "results",
            "heatRequirement", "heat_requirement", "processingTime", "processing_time",
            "conditions", "neoforge:conditions", "fabric:load_conditions");

    private RecipeCollisionDetector() {}

    public static List<RecipeCollisionFinding> detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static List<RecipeCollisionFinding> detect(RegistrySnapshot snapshot, TagIndex index) {
        var conditions = new RecipeConditions(snapshot, index);
        List<RecipeCollisionFinding> findings = new ArrayList<>();
        Map<Bucket, Map<String, List<Input>>> buckets = new HashMap<>();
        for (RecipeInfo recipe : snapshot.recipes().stream().sorted(Comparator.comparing(RecipeInfo::id)).toList()) {
            Input input = parse(recipe, index, conditions, snapshot);
            if (input == null) {
                continue;
            }
            Map<String, List<Input>> postings = buckets.computeIfAbsent(
                    new Bucket(input.station(), input.slots().size()), key -> new HashMap<>());
            // A match must share an item from every slot. Start with the slot with the fewest postings.
            Set<String> pivot = input.slots().stream().min(Comparator.comparingLong(slot ->
                    slot.stream().mapToLong(item -> postings.getOrDefault(item, List.of()).size()).sum()
            )).orElseThrow();
            Map<String, Input> candidates = new LinkedHashMap<>();
            for (String item : pivot) {
                postings.getOrDefault(item, List.of()).forEach(candidate -> candidates.put(candidate.recipe().id(), candidate));
            }
            for (Input previous : candidates.values()) {
                if (!previous.recipe().id().equals(recipe.id())
                        && !resourceId(previous.result()).equals(resourceId(input.result()))
                        && canCoexist(previous, input)) {
                    var finding = compare(previous, input);
                    if (finding != null) {
                        findings.add(finding);
                    }
                }
            }

            Set<String> items = new HashSet<>();
            input.slots().forEach(items::addAll);
            for (String item : items) {
                postings.computeIfAbsent(item, key -> new ArrayList<>()).add(input);
            }
        }
        findings.sort(Comparator.comparing(RecipeCollisionFinding::recipeA).thenComparing(RecipeCollisionFinding::recipeB));
        return List.copyOf(findings);
    }

    private static boolean canCoexist(Input a, Input b) {
        return a.conditions().entrySet().stream().noneMatch(entry ->
                Boolean.valueOf(!entry.getValue()).equals(b.conditions().get(entry.getKey())));
    }

    private static Input parse(RecipeInfo recipe, TagIndex index, RecipeConditions conditions, RegistrySnapshot snapshot) {
        String type = recipe.type();
        if (type == null || recipe.rawJson() == null) return null;
        boolean processing = RecipeFluids.create(type);
        if (!processing && ((!SHAPED.equals(type) && !SHAPELESS.equals(type) && !COOKING.contains(type))
                || recipe.resultItem() == null || "minecraft:air".equals(resourceId(recipe.resultItem()))
                || !knownItem(recipe.resultItem(), index))) {
            return null;
        }
        try {
            JsonObject json = conditions.activeRecipe(JsonParser.parseString(recipe.rawJson()).getAsJsonObject());
            if (json == null) {
                return null;
            }
            String serializer = string(json.get("type"));
            if (serializer == null || !type.equals(resourceId(serializer))) {
                return null;
            }
            var requirements = conditions.requirements(json);
            if (requirements == null) {
                return null;
            }
            if (processing) return processing(recipe, json, index, conditions, requirements, snapshot);
            Grid grid = SHAPED.equals(type) ? grid(json, index) : null;
            List<Set<String>> slots = switch (type) {
                case SHAPED -> grid == null ? List.of() : grid.cells().stream().filter(cell -> !cell.isEmpty()).toList();
                case SHAPELESS -> shapeless(json, index);
                default -> List.of(ingredient(json.get("ingredient"), index));
            };
            if (slots.isEmpty() || slots.stream().anyMatch(Set::isEmpty)) {
                return null;
            }
            return new Input(recipe, COOKING.contains(type) ? type : CRAFTING, slots, grid, requirements, recipe.resultItem());
        } catch (JsonParseException | IllegalStateException ignored) {
            return null;
        }
    }

    /** Compare only plain Create stacks. A measured fluid and a same-named item are separate inputs. */
    private static Input processing(RecipeInfo recipe, JsonObject json, TagIndex index, RecipeConditions conditions,
                                    Map<JsonElement, Boolean> requirements, RegistrySnapshot snapshot) {
        var catalog = snapshot.fluids();
        if (!catalog.available() || !PROCESSING_FIELDS.containsAll(json.keySet())
                || (json.has("heatRequirement") && json.has("heat_requirement"))) return null;
        String heat = "none";
        for (String key : List.of("heatRequirement", "heat_requirement")) {
            if (json.has(key)) heat = string(json.get(key));
        }
        if (heat == null || !Set.of("none", "heated", "superheated").contains(heat)) return null;
        var inputs = json.get("ingredients");
        var outputs = json.get("results");
        if (!smallArray(inputs) || !smallArray(outputs)) return null;
        var fluids = conditions.previewFluids(json, recipe.type());
        if (fluids.isEmpty()) return null;
        String unit = RecipeFluids.unit(snapshot.loader(), recipe.type());
        Map<Integer, Set<String>> fluidInputs = new HashMap<>();
        Map<Integer, String> fluidOutputs = new HashMap<>();
        for (var stack : fluids) {
            if (!stack.editable() || !catalog.contains(stack.selector())) return null;
            String amount = stack.amount() + " " + unit + " ";
            if (stack.output()) {
                if (stack.selector().startsWith("#")) return null;
                fluidOutputs.put(stack.slot(), amount + stack.selector());
            } else {
                var ids = stack.selector().startsWith("#") ? catalog.members(stack.selector()) : List.of(stack.selector());
                var options = new TreeSet<String>();
                for (String id : ids) options.add(amount + id);
                fluidInputs.put(stack.slot(), options);
            }
        }
        List<Set<String>> slots = new ArrayList<>();
        for (var element : inputs.getAsJsonArray()) {
            var choices = fluidInputs.get(slots.size());
            if (choices == null) {
                if (!RecipeJsonIngredients.simpleSlot(element)) return null;
                choices = ingredient(element, index);
            }
            if (choices.isEmpty()) return null;
            slots.add(choices);
        }
        var results = new ArrayList<String>();
        for (var element : outputs.getAsJsonArray()) {
            String result = fluidOutputs.get(results.size());
            if (result == null) result = processingItem(element, index);
            if (result == null) return null;
            results.add(result);
        }
        results.sort(String::compareTo);
        return new Input(recipe, recipe.type() + "/" + heat, slots, null, requirements, String.join(" + ", results));
    }

    private static boolean smallArray(JsonElement element) {
        return element != null && element.isJsonArray() && !element.getAsJsonArray().isEmpty()
                && element.getAsJsonArray().size() <= 9;
    }

    private static String processingItem(JsonElement element, TagIndex index) {
        if (!element.isJsonObject()) return null;
        var output = element.getAsJsonObject();
        String key = output.has("id") ? "id" : "item";
        if (!Set.of(key, "count").containsAll(output.keySet())) return null;
        String id = resourceId(string(output.get(key)));
        if (id == null || "minecraft:air".equals(id) || !knownItem(id, index)) return null;
        if (!output.has("count")) return id;
        var count = output.get("count");
        if (!count.isJsonPrimitive() || !count.getAsJsonPrimitive().isNumber()
                || !count.getAsString().matches("[1-9][0-9]*")) return null;
        return "1".equals(count.getAsString()) ? id : count.getAsString() + "x " + id;
    }

    private static List<Set<String>> shapeless(JsonObject json, TagIndex index) {
        JsonElement ingredients = json.get("ingredients");
        if (ingredients == null || !ingredients.isJsonArray()) {
            return List.of();
        }
        List<Set<String>> slots = new ArrayList<>();
        for (JsonElement element : ingredients.getAsJsonArray()) {
            slots.add(ingredient(element, index));
        }
        // Order does not matter in the game. One fixed order gives recipes with equal ingredients equal witnesses.
        slots.sort(Comparator.<Set<String>>comparingInt(Set::size).thenComparingInt(Set::hashCode));
        return slots;
    }

    private static Grid grid(JsonObject json, TagIndex index) {
        var pattern = json.get("pattern");
        var key = json.get("key");
        if (pattern == null || !pattern.isJsonArray() || key == null || !key.isJsonObject()) {
            return null;
        }
        List<String> rows = new ArrayList<>();
        int width = -1;
        int left = Integer.MAX_VALUE;
        int right = -1;
        Set<Character> used = new HashSet<>();
        for (JsonElement element : pattern.getAsJsonArray()) {
            String row = string(element);
            if (row == null || (width != -1 && width != row.length())) {
                return null;
            }
            width = row.length();
            rows.add(row);
            for (int x = 0; x < width; x++) {
                if (row.charAt(x) != ' ') {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    used.add(row.charAt(x));
                }
            }
        }
        if (right < 0 || used.size() != key.getAsJsonObject().size()) {
            return null;
        }
        Map<Character, Set<String>> selectors = new HashMap<>();
        for (char symbol : used) {
            Set<String> items = ingredient(key.getAsJsonObject().get(String.valueOf(symbol)), index);
            if (items.isEmpty()) {
                return null;
            }
            selectors.put(symbol, items);
        }
        int first = 0;
        int last = rows.size() - 1;
        while (rows.get(first).chars().allMatch(c -> c == ' ')) first++;
        while (rows.get(last).chars().allMatch(c -> c == ' ')) last--;
        List<Set<String>> cells = new ArrayList<>();
        for (String row : rows.subList(first, last + 1)) {
            for (int x = left; x <= right; x++) {
                cells.add(selectors.getOrDefault(row.charAt(x), Set.of()));
            }
        }
        return new Grid(right - left + 1, cells);
    }

    private static Set<String> ingredient(JsonElement element, TagIndex index) {
        if (element == null) {
            return Set.of();
        }
        if (element.isJsonArray()) {
            Set<String> alternatives = new TreeSet<>();
            for (JsonElement option : element.getAsJsonArray()) {
                alternatives.addAll(ingredient(option, index));
            }
            return alternatives;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            String id = element.getAsString();
            if (id.startsWith("#")) return id.length() == 1 ? Set.of() : index.members(resourceId(id.substring(1)));
            if (id.isBlank() || "minecraft:air".equals(resourceId(id)) || !knownItem(id, index)) return Set.of();
            return Set.of(resourceId(id));
        }
        if (!element.isJsonObject()) {
            return Set.of();
        }
        JsonObject selector = element.getAsJsonObject();
        // Loader-specific predicates can constrain NBT or components, even when they name an item.
        if (selector.size() != 1) {
            return Set.of();
        }
        String tag = string(selector.get("tag"));
        if (tag != null) {
            return index.members(resourceId(tag));
        }
        String item = string(selector.get("item"));
        if (item != null && !"minecraft:air".equals(resourceId(item)) && knownItem(item, index)) {
            return Set.of(resourceId(item));
        }
        return Set.of();
    }

    private static RecipeCollisionFinding compare(Input a, Input b) {
        String witness;
        String reason;
        if (a.grid() != null && b.grid() != null) {
            witness = shapedWitness(a.grid(), b.grid());
            reason = "Both shaped recipes accept this crafting grid, allowing horizontal mirroring.";
        } else {
            // Anchor the matching on shaped slots when possible so the witness can be rendered as a grid.
            Input first = b.grid() != null ? b : a;
            Input other = first == a ? b : a;
            String[] items = multisetWitness(first.slots(), other.slots());
            if (items == null) {
                return null;
            }
            // Sorted, so recipes that take the same items in another order get the same witness.
            if (first.grid() == null) Arrays.sort(items);
            witness = first.grid() == null ? String.join(" + ", items) : renderGrid(first.grid(), items);
            if (RecipeFluids.create(a.recipe().type())) {
                reason = "Both recipes use these inputs with the same heat requirement. Check machine filters before disabling either.";
            } else {
                reason = a.station().equals(CRAFTING) ? "Both recipes accept this crafting input."
                        : "Both recipes accept this input in the same cooking station.";
            }
        }
        if (witness == null) {
            return null;
        }
        if (!a.conditions().isEmpty() || !b.conditions().isEmpty()) {
            reason += " The overlap depends on recipe load conditions.";
        }
        RecipeInfo left = a.recipe();
        RecipeInfo right = b.recipe();
        return new RecipeCollisionFinding("collision:" + left.id() + "|" + right.id(), left.id(), right.id(),
                left.modId(), right.modId(), left.type().equals(right.type()) ? left.type() : CRAFTING,
                a.result(), b.result(), witness, reason);
    }

    private static String shapedWitness(Grid a, Grid b) {
        if (a.width() != b.width() || a.cells().size() != b.cells().size()) {
            return null;
        }
        for (boolean mirror : List.of(false, true)) {
            List<String> items = new ArrayList<>();
            for (int i = 0; i < a.cells().size(); i++) {
                int column = i % a.width();
                int j = mirror ? i - column + a.width() - 1 - column : i;
                Set<String> left = a.cells().get(i);
                Set<String> right = b.cells().get(j);
                if (left.isEmpty() && right.isEmpty()) {
                    continue;
                }
                String item = intersection(left, right);
                if (item == null) {
                    break;
                }
                items.add(item);
            }
            if (items.size() == a.occupiedCount()) {
                return renderGrid(a, items.toArray(String[]::new));
            }
        }
        return null;
    }

    private static String[] multisetWitness(List<Set<String>> a, List<Set<String>> b) {
        int n = a.size();
        String[][] edges = new String[n][n];
        int[] matched = new int[n];
        Arrays.fill(matched, -1);
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                edges[i][j] = intersection(a.get(i), b.get(j));
            }
            if (!assign(i, edges, matched, new boolean[n])) {
                return null;
            }
        }
        String[] result = new String[n];
        for (int j = 0; j < n; j++) {
            result[matched[j]] = edges[matched[j]][j];
        }
        return result;
    }

    private static boolean assign(int i, String[][] edges, int[] matched, boolean[] visited) {
        // Take a free slot first. Moving earlier matches without need gives similar recipes different witnesses.
        for (int j = 0; j < matched.length; j++) {
            if (matched[j] == -1 && edges[i][j] != null) {
                matched[j] = i;
                return true;
            }
        }
        for (int j = 0; j < matched.length; j++) {
            if (!visited[j] && edges[i][j] != null) {
                visited[j] = true;
                if (matched[j] == -1 || assign(matched[j], edges, matched, visited)) {
                    matched[j] = i;
                    return true;
                }
            }
        }
        return false;
    }

    private static String intersection(Set<String> a, Set<String> b) {
        Set<String> small = a.size() <= b.size() ? a : b;
        Set<String> other = small == a ? b : a;
        return small.stream().filter(other::contains).findFirst().orElse(null);
    }

    private static String renderGrid(Grid grid, String[] items) {
        var rows = new ArrayList<String>();
        int next = 0;
        for (int i = 0; i < grid.cells().size(); i += grid.width()) {
            var row = new ArrayList<String>();
            for (Set<String> cell : grid.cells().subList(i, i + grid.width())) {
                row.add(cell.isEmpty() ? "—" : items[next++]);
            }
            rows.add(String.join(", ", row));
        }
        return String.join(" / ", rows);
    }

    private static boolean knownItem(String item, TagIndex index) {
        return index.itemIds().isEmpty() || index.itemIds().contains(resourceId(item));
    }

    private record Grid(int width, List<Set<String>> cells) {
        int occupiedCount() {
            return (int) cells.stream().filter(cell -> !cell.isEmpty()).count();
        }
    }

    private record Input(RecipeInfo recipe, String station, List<Set<String>> slots, Grid grid,
                         Map<JsonElement, Boolean> conditions, String result) {}

    private record Bucket(String station, int slots) {}
}
