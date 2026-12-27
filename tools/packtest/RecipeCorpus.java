package dev.lasu.matchpatch.core.selftest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.lasu.matchpatch.core.analyze.RecipeConditions;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.KubeJSExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.FluidCatalog;
import dev.lasu.matchpatch.core.model.MinecraftVersion;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeJsonIngredients;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.UiSyncPayload;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** Exercise installed mod resources without running mod code. The replacement registry is synthetic. */
public final class RecipeCorpus {
    private static final Pattern RECIPE = Pattern.compile("data/([^/]+)/recipes?/(.+)\\.json");
    private static final String WATER = "minecraft:water";
    private static final FluidCatalog FLUIDS = new FluidCatalog(Map.of(WATER, "minecraft:water_bucket"),
            Map.of("test:water", List.of(WATER)));
    private final String version;
    private final String loader;
    private final Map<String, Integer> types = new TreeMap<>();
    private int recipes, items, namedSlots, machines, fluidSlots, amounts, constrained;

    private RecipeCorpus(String version, String loader) {
        this.version = version;
        this.loader = loader;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) throw new IllegalArgumentException("Expected version, loader and mod jars");
        var test = new RecipeCorpus(args[0], args[1]);
        for (int i = 2; i < args.length; i++) test.inspect(args[i]);
        if (test.recipes == 0) throw new AssertionError("No recipes found");
        System.out.printf("PASS %s %s: %d recipes (%d types), %d item rewrites, %d named slot edits, %d supported machine recipes, "
                        + "%d fluid slots (%d writable, %d read only)%n", test.loader, test.version,
                test.recipes, test.types.size(), test.items, test.namedSlots, test.machines, test.fluidSlots,
                test.amounts, test.constrained);
    }

    private void inspect(String file) throws Exception {
        int before = recipes;
        try (ZipFile zip = new ZipFile(file)) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                var match = RECIPE.matcher(entry.getName());
                if (!match.matches()) continue;
                try (var reader = new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8)) {
                    var source = JsonParser.parseReader(reader);
                    if (!source.isJsonObject() || !source.getAsJsonObject().has("type")) continue;
                    check(match.group(1), match.group(2), source.getAsJsonObject());
                } catch (RuntimeException | AssertionError failure) {
                    throw new AssertionError(file + " / " + entry.getName(), failure);
                }
            }
        }
        if (recipes > before) System.out.println(file + " · " + (recipes - before) + " recipes");
    }

    private void check(String mod, String path, JsonObject source) {
        String id = mod + ":" + path;
        String type = source.get("type").getAsString();
        types.merge(type, 1, Integer::sum);
        recipes++;
        var ingredients = RecipeJsonIngredients.items(source);
        var recipe = new RecipeInfo(id, mod, type, "minecraft:air", 0, ingredients, source.toString());
        var snapshot = new RegistrySnapshot(version, loader, "c", "", List.of(), List.of(), Map.of(),
                List.of(recipe), List.of(), List.of(), Map.of(), Map.of(), FLUIDS);
        var grid = UiSyncPayload.recipeGrid(recipe, null, new RecipeConditions(snapshot));
        if (!ingredients.isEmpty()) {
            var first = ingredients.get(0);
            String from = ("tag".equals(first.kind()) ? "#" : "") + first.value();
            var plan = new PatchPlan(version, loader, "test", List.of(),
                    List.of(new PatchPlan.RecipeRewrite(id, from, "item:test:replacement", null)), List.of());
            var result = DatapackExporter.rewrittenRecipes(snapshot, plan).get(id);
            if (RecipeJsonIngredients.items(result).stream().noneMatch(i -> "test:replacement".equals(i.value()))) {
                throw new AssertionError("No item rewrite for " + from);
            }
            if (!RecipeFluids.read(result, type).equals(grid.fluids())) throw new AssertionError("Item edit changed fluid");
            for (String key : List.of("result", "results", "output", "outputs", "conditions", "neoforge:conditions")) {
                if (source.has(key) && !source.get(key).equals(result.get(key))) throw new AssertionError("Changed " + key);
            }
            items++;
        }
        checkNamedSlot(source, grid, snapshot);
        if (!RecipeFluids.supported(type)) return;
        machines++;
        int expected = switch (type) {
            case "mekanism:reaction", "mekanism:washing" -> measured(source.get("fluidInput"));
            case "mekanism:separating" -> measured(source.get("input"));
            default -> measured(source);
        };
        if (grid.fluids().size() != expected) throw new AssertionError("Expected " + expected + " fluid slots");
        var changed = source.deepCopy();
        var edits = new ArrayList<PatchPlan.RecipeRewrite>();
        for (var fluid : grid.fluids()) {
            fluidSlots++;
            if (!fluid.output() && (grid.canEditItem(fluid.slot()) || !grid.slots3x3().get(fluid.slot()).isEmpty())) {
                throw new AssertionError("Exposed as item " + fluid);
            }
            if (!fluid.editable()) {
                constrained++;
                continue;
            }
            var entry = RecipeFluids.target(changed, fluid);
            String to = fluid.output() || fluid.selector().startsWith("#") ? WATER : "#test:water";
            var edit = new PatchPlan.FluidEdit(fluid, to, fluid.amount() + 1);
            edits.add(new PatchPlan.RecipeRewrite(id, edit));
            boolean modern = version.equals("1.21.1");
            if (fluid.output()) {
                entry.addProperty(modern ? "id" : "fluid", to);
            } else if (!RecipeFluids.create(type)) {
                entry.remove(to.startsWith("#") ? "fluid" : "tag");
                entry.addProperty(to.startsWith("#") ? "tag" : "fluid", to.startsWith("#") ? to.substring(1) : to);
            } else if (to.startsWith("#")) {
                entry.remove("fluid");
                entry.remove("nbt");
                if (modern) entry.addProperty("type", "neoforge:tag");
                entry.addProperty(modern ? "tag" : "fluidTag", "test:water");
            } else {
                entry.remove(modern ? "tag" : "fluidTag");
                if (modern) entry.addProperty("type", "neoforge:single");
                else entry.add("nbt", new JsonObject());
                entry.addProperty("fluid", WATER);
            }
            entry.addProperty("amount", edit.amount());
            amounts++;
        }
        if (edits.isEmpty()) return;
        var plan = new PatchPlan(version, loader, "test", List.of(), edits, List.of());
        String resource = "data/" + mod + "/" + MinecraftVersion.of(version).recipes + "/" + path + ".json";
        String data = DatapackExporter.export(snapshot, plan).get(resource);
        if (!changed.equals(JsonParser.parseString(data))) throw new AssertionError("Unexpected export " + data);
        if (!Map.of("kubejs/" + resource, data).equals(KubeJSExporter.export(snapshot, plan))) {
            throw new AssertionError("Different KubeJS resource");
        }
        var after = RecipeFluids.read(JsonParser.parseString(data).getAsJsonObject(), type);
        for (var rewrite : edits) {
            var edit = rewrite.fluid();
            if (!after.contains(new RecipeFluids.Stack(edit.slot(), edit.output(), edit.to(), edit.amount(), true))) {
                throw new AssertionError("Lost " + edit);
            }
        }
    }

    /** Check real wrapper counts and replace an entire alternative group, leaving every sibling untouched. */
    private void checkNamedSlot(JsonObject source, UiSyncPayload.RecipeGridInfo grid, RegistrySnapshot snapshot) {
        String type = grid.recipeType();
        if (!List.of("mekanism:crushing", "mekanism:enriching", "mekanism:reaction",
                "pneumaticcraft:thermo_plant").contains(type)) return;
        var expected = source.deepCopy();
        var owner = expected;
        String key = "ingredient";
        int count = 1;
        if (type.equals("pneumaticcraft:thermo_plant")) {
            if (source.has("inputs")) {
                owner = expected.getAsJsonObject("inputs");
                key = "item";
            } else key = "item_input";
        } else {
            owner = expected.getAsJsonObject(type.equals("mekanism:reaction") ? "itemInput" : "input");
            if (owner.has("amount")) count = owner.get("amount").getAsInt();
        }
        if (!owner.has(key) || !RecipeJsonIngredients.simpleSlot(owner.get(key))) return;
        var slot = grid.slots3x3().get(0);
        if (slot.isEmpty() || !grid.canEditItem(0) || grid.inputCount(0) != count) {
            throw new AssertionError("Wrong machine input " + grid);
        }
        for (int i = 1; i < 9; i++) {
            if (!grid.slots3x3().get(i).isEmpty() || grid.canEditItem(i)) throw new AssertionError("Extra slot " + i);
        }
        var tag = new JsonObject();
        tag.addProperty("tag", "test:alternative");
        owner.add(key, tag);
        var change = new PatchPlan.RecipeRewrite(grid.recipeId(), slot.get(0), "#test:alternative", null, 0);
        var plan = new PatchPlan(version, loader, "test", List.of(), List.of(change), List.of());
        var actual = DatapackExporter.rewrittenRecipes(snapshot, plan).get(grid.recipeId());
        if (!expected.equals(actual)) throw new AssertionError("Slot edit changed other fields " + actual);
        namedSlots++;
    }

    /** Independent count for these serializers' bundled recipes. Exclude amounts in predicates and metadata. */
    private static int measured(com.google.gson.JsonElement node) {
        int count = 0;
        if (node.isJsonObject()) {
            var object = node.getAsJsonObject();
            if (object.has("amount")) return 1;
            for (var field : object.entrySet()) {
                if (!field.getKey().endsWith("conditions")) count += measured(field.getValue());
            }
        } else if (node.isJsonArray()) {
            for (var child : node.getAsJsonArray()) count += measured(child);
        }
        return count;
    }
}
