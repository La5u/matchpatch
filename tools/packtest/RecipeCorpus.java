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
    private int recipes, items, machines, fluidSlots, amounts, constrained;

    private RecipeCorpus(String version, String loader) {
        this.version = version;
        this.loader = loader;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) throw new IllegalArgumentException("Expected version, loader and mod jars");
        var test = new RecipeCorpus(args[0], args[1]);
        for (int i = 2; i < args.length; i++) test.inspect(args[i]);
        if (test.recipes == 0) throw new AssertionError("No recipes found");
        System.out.printf("PASS %s %s: %d recipes (%d types), %d item rewrites, %d supported machine recipes, "
                        + "%d fluid slots (%d writable, %d read only)%n", test.loader, test.version,
                test.recipes, test.types.size(), test.items, test.machines, test.fluidSlots, test.amounts, test.constrained);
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
