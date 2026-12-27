package dev.lasu.matchpatch.core.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Schema-defined positions for machines that keep their fluid stacks in named fields. */
final class MachineFluidFields {
    private static final Set<String> TYPES = Set.of("mekanism:evaporating", "mekanism:reaction", "mekanism:washing",
            "mekanism:separating", "pneumaticcraft:fluid_mixer", "pneumaticcraft:heat_frame_cooling",
            "pneumaticcraft:thermo_plant", "pneumaticcraft:refinery");

    private MachineFluidFields() {}

    static boolean supports(String type) {
        return type != null && TYPES.contains(type);
    }

    enum Format { MEKANISM, PNEUMATIC, PNEUMATIC_NEO }

    record Field(JsonElement value, int slot, boolean output, Format format) {
        boolean matches(String version, String loader) {
            return format == Format.PNEUMATIC_NEO
                    ? "1.21.1".equals(version) && "neoforge".equals(loader)
                    : "1.20.1".equals(version) && "forge".equals(loader);
        }

        boolean simple() {
            if (!value.isJsonObject()) return false;
            var stack = value.getAsJsonObject();
            if (output) return stack.keySet().equals(Set.of("amount", format == Format.PNEUMATIC_NEO ? "id" : "fluid"));
            String selector = stack.has("tag") ? "tag" : "fluid";
            if (format != Format.PNEUMATIC) return stack.keySet().equals(Set.of("amount", selector));
            return stack.keySet().equals(Set.of("amount", selector, "type"))
                    && "pneumaticcraft:fluid".equals(RecipeFluids.string(stack.get("type")));
        }
    }

    static List<Field> fields(JsonObject recipe, String type) {
        var fields = new ArrayList<Field>();
        switch (type) {
            case "mekanism:evaporating" -> {
                fields.add(new Field(recipe.get("input"), 0, false, Format.MEKANISM));
                fields.add(new Field(recipe.get("output"), 0, true, Format.MEKANISM));
            }
            case "mekanism:reaction" -> fields.add(new Field(recipe.get("fluidInput"), 1, false, Format.MEKANISM));
            case "mekanism:washing" -> fields.add(new Field(recipe.get("fluidInput"), 0, false, Format.MEKANISM));
            case "mekanism:separating" -> fields.add(new Field(recipe.get("input"), 0, false, Format.MEKANISM));
            case "pneumaticcraft:heat_frame_cooling" -> {
                var input = object(recipe.get("input"));
                if (input.has("type")) {
                    if ("pneumaticcraft:fluid".equals(RecipeFluids.string(input.get("type")))) {
                        fields.add(new Field(input, 0, false, Format.PNEUMATIC));
                    }
                } else {
                    fields.add(new Field(input.get("fluid"), 0, false, Format.PNEUMATIC_NEO));
                }
            }
            case "pneumaticcraft:fluid_mixer" -> {
                for (int i = 0; i < 2; i++) {
                    var input = recipe.get("input" + (i + 1));
                    fields.add(new Field(input, i, false, object(input).has("type") ? Format.PNEUMATIC : Format.PNEUMATIC_NEO));
                }
                var output = recipe.get("fluid_output");
                fields.add(new Field(output, 0, true, object(output).has("id") ? Format.PNEUMATIC_NEO : Format.PNEUMATIC));
            }
            case "pneumaticcraft:thermo_plant" -> {
                // Reserve the first slot for the item input on both versions.
                if (recipe.has("inputs") || recipe.has("outputs")) {
                    fields.add(new Field(object(recipe.get("inputs")).get("fluid"), 1, false, Format.PNEUMATIC_NEO));
                    fields.add(new Field(object(recipe.get("outputs")).get("fluid_output"), 0, true, Format.PNEUMATIC_NEO));
                } else {
                    fields.add(new Field(recipe.get("fluid_input"), 1, false, Format.PNEUMATIC));
                    fields.add(new Field(recipe.get("fluid_output"), 0, true, Format.PNEUMATIC));
                }
            }
            case "pneumaticcraft:refinery" -> {
                boolean neo = recipe.has("outputs");
                var format = neo ? Format.PNEUMATIC_NEO : Format.PNEUMATIC;
                fields.add(new Field(recipe.get("input"), 0, false, format));
                var outputs = recipe.get(neo ? "outputs" : "results");
                if (outputs != null && outputs.isJsonArray()) {
                    int slot = 0;
                    for (var output : outputs.getAsJsonArray()) fields.add(new Field(output, slot++, true, format));
                }
            }
        }
        fields.removeIf(field -> field.value() == null);
        return fields;
    }

    private static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }
}
