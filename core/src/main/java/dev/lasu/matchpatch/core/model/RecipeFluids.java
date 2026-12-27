package dev.lasu.matchpatch.core.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Fluid evidence from the active recipe resource. Only known, unconstrained Create stacks are writable. */
public final class RecipeFluids {
    private static final Set<String> CREATE = Set.of("create:mixing", "create:filling", "create:compacting", "create:emptying");
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final List<String> INPUTS = List.of("ingredient", "input", "inputs", "fluidInput", "fluid_input",
            "inputFluid", "input_fluid", "fluidInputs", "fluid_inputs", "input1", "input2", "fluid", "tea_fluid");
    private static final List<String> OUTPUTS = List.of("result", "output", "outputs", "fluidOutput", "fluid_output",
            "outputFluid", "output_fluid", "fluidOutputs", "fluid_outputs");

    private RecipeFluids() {}

    /** Slot is the original array index, or -1 outside the top-level arrays. Zero amount means unspecified. */
    public record Stack(int slot, boolean output, String selector, long amount, boolean editable) {
        public String describe(String loader, String type) {
            return selector + (amount > 0 ? " · " + amount + " " + unit(loader, type) : "");
        }
    }

    public static String unit(String loader, String type) {
        if ("fabric".equals(loader) && !supported(type)) return "units";
        return createUnit(loader);
    }

    public static String createUnit(String loader) {
        return "fabric".equals(loader) ? "droplets" : "mB";
    }

    public static boolean supported(String type) {
        return type != null && CREATE.contains(type);
    }

    public static List<Stack> read(RecipeInfo recipe) {
        return read(recipe, json -> read(json, recipe.type()));
    }

    public static List<Stack> read(RecipeInfo recipe, java.util.function.Function<JsonObject, List<Stack>> parse) {
        String raw = recipe.rawJson();
        if (raw == null || !(raw.contains("fluid") || raw.contains("Fluid") || raw.contains("amount"))) {
            return List.of();
        }
        try {
            var json = JsonParser.parseString(raw);
            return json.isJsonObject() ? parse.apply(json.getAsJsonObject()) : List.of();
        } catch (com.google.gson.JsonParseException ignored) {
            return List.of();
        }
    }

    public static List<Stack> read(JsonObject recipe, String type) {
        var stacks = new ArrayList<Stack>();
        boolean create = supported(type) && type.equals(string(recipe.get("type")));
        array(recipe, type, false, create, stacks);
        for (String field : INPUTS) {
            var input = recipe.get(field);
            if (input == null) continue;
            boolean output = "fluid".equals(field) && ("kaleidoscope_tavern:pressing_tub".equals(type)
                    || "EMPTYING".equals(string(recipe.get("mode"))));
            boolean explicit = field.contains("fluid") || field.contains("Fluid") || "mekanism:evaporating".equals(type)
                    || "pneumaticcraft:refinery".equals(type) || "pneumaticcraft:fluid_mixer".equals(type);
            if (explicit && string(input) != null) {
                add(stacks, -1, output, string(input), amount(recipe.get("fluid_amount")), false);
            } else {
                collect(input, -1, output, explicit, false, stacks);
            }
        }
        array(recipe, type, true, create, stacks);
        for (String field : OUTPUTS) {
            var output = recipe.get(field);
            if (output != null) collect(output, -1, true, field.contains("fluid") || field.contains("Fluid")
                    || "pneumaticcraft:refinery".equals(type), false, stacks);
        }
        if ("create:sequenced_assembly".equals(type) && recipe.has("sequence") && recipe.get("sequence").isJsonArray()) {
            for (var step : recipe.getAsJsonArray("sequence")) {
                if (!step.isJsonObject()) continue;
                var object = step.getAsJsonObject();
                if (!supported(string(object.get("type")))) continue;
                for (var stack : read(object, string(object.get("type")))) {
                    stacks.add(new Stack(-1, stack.output(), stack.selector(), stack.amount(), false));
                }
            }
        }
        return List.copyOf(stacks);
    }

    /** A recognized selector can still belong to a different loader's serialization format. */
    public static boolean matchesFormat(JsonObject recipe, Stack stack, String version, String loader) {
        if (!stack.editable()) return false;
        var target = recipe.getAsJsonArray(stack.output() ? "results" : "ingredients")
                .get(stack.slot()).getAsJsonObject();
        boolean modern = stack.output() ? target.has("id") : target.has("type");
        return modern ? "1.21.1".equals(version) && "neoforge".equals(loader)
                : "1.20.1".equals(version) && ("forge".equals(loader) || "fabric".equals(loader));
    }

    private static void array(JsonObject recipe, String type, boolean output, boolean create, List<Stack> stacks) {
        var value = recipe.get(output ? "results" : "ingredients");
        if (value == null || !value.isJsonArray()) return;
        var array = value.getAsJsonArray();
        for (int i = 0; i < array.size(); i++) {
            collect(array.get(i), i, output, create || "pneumaticcraft:refinery".equals(type),
                    create && array.size() <= 9, stacks);
        }
    }

    private static void collect(JsonElement value, int slot, boolean output, boolean fluidField, boolean editable,
                                List<Stack> stacks) {
        if (value.isJsonArray()) {
            for (var option : value.getAsJsonArray()) collect(option, slot, output, fluidField, false, stacks);
            return;
        }
        if (!value.isJsonObject()) return;
        var stack = value.getAsJsonObject();
        String kind = string(stack.get("type"));
        long amount = amount(stack.get(stack.has("Amount") ? "Amount" : "amount"));
        String id = string(stack.get("fluid"));
        if (id == null) id = string(stack.get("FluidName"));
        if (id == null && "neoforge:components".equals(kind)) id = string(stack.get("fluids"));
        String tag = string(stack.get("fluidTag"));
        if (tag == null) tag = string(stack.get("fluid_tag"));
        if (fluidField || "pneumaticcraft:fluid".equals(kind) || "FLUID".equals(kind)
                || ("neoforge:tag".equals(kind) && stack.has("amount"))) {
            if (id == null && (amount > 0 || "FLUID".equals(kind))) id = string(stack.get("id"));
            if (tag == null && (stack.has("amount") || slot < 0)) tag = string(stack.get("tag"));
        }
        if (id != null || tag != null) {
            add(stacks, slot, output, id == null ? "#" + tag : id, amount,
                    editable && amount > 0 && amount <= Integer.MAX_VALUE && simple(stack, output));
            return;
        }
        // Wrappers such as PneumaticCraft's inputs.fluid can sit next to an independent inputs.item.
        for (String field : List.of("fluid", "fluid_input", "fluid_output")) {
            var child = stack.get(field);
            if (child != null) collect(child, -1, output, true, false, stacks);
        }
    }

    private static boolean simple(JsonObject object, boolean output) {
        if (!object.has("amount")) return false;
        if (output) return object.keySet().equals(Set.of("amount", "fluid")) || object.keySet().equals(Set.of("amount", "id"));
        if (object.has("type")) {
            String type = string(object.get("type"));
            return "neoforge:single".equals(type) && object.keySet().equals(Set.of("type", "amount", "fluid"))
                    || "neoforge:tag".equals(type) && object.keySet().equals(Set.of("type", "amount", "tag"));
        }
        return object.keySet().equals(Set.of("amount", "fluidTag"))
                || object.keySet().equals(Set.of("amount", "fluid"))
                || object.keySet().equals(Set.of("amount", "fluid", "nbt")) && object.get("nbt").isJsonObject()
                && object.getAsJsonObject("nbt").size() == 0;
    }

    private static void add(List<Stack> stacks, int slot, boolean output, String selector, long amount, boolean editable) {
        boolean tag = selector.startsWith("#");
        String id = tag ? selector.substring(1) : selector;
        if (!id.contains(":")) id = "minecraft:" + id;
        if (ID.matcher(id).matches()) stacks.add(new Stack(slot, output, tag ? "#" + id : id, amount, editable));
    }

    private static long amount(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return 0;
        try {
            return Math.max(0, value.getAsBigDecimal().longValueExact());
        } catch (ArithmeticException | NumberFormatException ignored) {
            return 0;
        }
    }

    private static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }
}
