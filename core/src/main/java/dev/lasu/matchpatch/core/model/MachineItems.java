package dev.lasu.matchpatch.core.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Set;

/** Machine fields whose positions are independent of vanilla's ingredients array. */
public final class MachineItems {
    private MachineItems() {}

    /** Replace the selector inside the wrapper, preserving the required item count. */
    public record Input(JsonObject owner, String key, int count) {
        public JsonElement selector() { return owner.get(key); }
    }

    public record Preview(String item, int count) {}

    public static Input input(JsonObject source, String type) {
        if (type == null || !type.equals(RecipeFluids.string(source.get("type"))) || source.has("ingredients")
                || source.has("ingredient") || source.has("pattern")) return null;
        return switch (type) {
            case "pneumaticcraft:thermo_plant" -> source.has("inputs")
                    ? input(object(source.get("inputs")), "item", 1) : input(source, "item_input", 1);
            case "mekanism:crushing", "mekanism:enriching", "mekanism:reaction" -> {
                var wrapper = object(source.get(type.equals("mekanism:reaction") ? "itemInput" : "input"));
                if (wrapper == null || !Set.of("ingredient", "amount").containsAll(wrapper.keySet())) yield null;
                yield input(wrapper, "ingredient", count(wrapper.get("amount")));
            }
            default -> null;
        };
    }

    private static Input input(JsonObject owner, String key, int count) {
        if (owner == null || count < 1) return null;
        var value = owner.get(key);
        if (value == null || (!value.isJsonObject() && !value.isJsonArray())
                || !RecipeJsonIngredients.simpleSlot(value)) return null;
        return new Input(owner, key, count);
    }

    /** When getResultItem returns air, show the declared item without claiming the machine has a fixed result. */
    public static Preview preview(JsonObject source, String type) {
        if (type == null || !type.equals(RecipeFluids.string(source.get("type")))) return null;
        JsonObject outputs = object(source.get("outputs"));
        var result = object(switch (type) {
            case "pneumaticcraft:thermo_plant", "pneumaticcraft:fluid_mixer" ->
                    (outputs == null ? source : outputs).get("item_output");
            case "pneumaticcraft:heat_frame_cooling" -> source.get(source.has("output") ? "output" : "result");
            case "mekanism:reaction" -> source.get("itemOutput");
            default -> null;
        });
        if (result == null) return null;
        String key = result.has("id") ? "id" : "item";
        if (!Set.of(key, "count").containsAll(result.keySet())) return null;
        String id = RecipeFluids.string(result.get(key));
        int count = count(result.get("count"));
        if (id == null || count <= 0 || !id.matches("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+")) return null;
        if (!id.contains(":")) id = "minecraft:" + id;
        return "minecraft:air".equals(id) ? null : new Preview(id, count);
    }

    private static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static int count(JsonElement value) {
        if (value == null) return 1;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return 0;
        try {
            return value.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException ignored) {
            return 0;
        }
    }
}
