package dev.lasu.matchpatch.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Uses snapshot data for built-in conditions and retains unresolved predicates for pairwise checks. */
public final class RecipeConditions {
    private final String loader;
    private final String version;
    private final String key;
    private final Set<String> mods;
    private final TagIndex index;
    private final Set<String> tags;

    public RecipeConditions(RegistrySnapshot snapshot) {
        this(snapshot, new TagIndex(snapshot));
    }

    RecipeConditions(RegistrySnapshot snapshot, TagIndex index) {
        loader = snapshot.loader();
        version = snapshot.mcVersion();
        key = "neoforge".equals(snapshot.loader()) ? "neoforge:conditions" : "conditions";
        mods = snapshot.mods().stream().map(ModInfo::modId).collect(Collectors.toSet());
        tags = snapshot.tags().keySet();
        this.index = index;
    }

    public List<RecipeFluids.Stack> fluids(RecipeInfo recipe) {
        return RecipeFluids.read(recipe, json -> {
            var active = editableRecipe(json, recipe.type());
            return active == null ? List.of() : previewFluids(active, recipe.type());
        });
    }

    public List<RecipeFluids.Stack> previewFluids(JsonObject active, String type) {
        var stacks = RecipeFluids.read(active, type);
        if (stacks.isEmpty()) return stacks;
        return stacks.stream().map(stack -> !stack.editable() || RecipeFluids.matchesFormat(active, stack, version, loader)
                ? stack : new RecipeFluids.Stack(stack.slot(), stack.output(), stack.selector(), stack.amount(), false)).toList();
    }

    /** Resolves a conditional source for editing only when it matches the live serializer. */
    public JsonObject editableRecipe(JsonObject recipe, String liveType) {
        if (!"forge:conditional".equals(string(recipe.get("type")))) return recipe;
        JsonObject active = activeRecipe(recipe);
        return active != null && java.util.Objects.equals(liveType, resourceId(string(active.get("type"))))
                ? active : null;
    }

    JsonObject activeRecipe(JsonObject recipe) {
        if (!key.equals("conditions") || !"forge:conditional".equals(string(recipe.get("type")))) {
            return recipe;
        }
        JsonElement branches = recipe.get("recipes");
        var outerRequirements = requirements(recipe);
        if (!isArray(branches) || outerRequirements == null || !outerRequirements.isEmpty()) {
            return null;
        }
        // Forge picks the first enabled branch. An unresolved earlier branch can shadow later ones.
        for (JsonElement branch : branches.getAsJsonArray()) {
            if (!branch.isJsonObject()) {
                return null;
            }
            JsonObject candidate = branch.getAsJsonObject();
            var requirements = requirements(candidate);
            if (requirements == null) {
                continue;
            }
            JsonElement nested = candidate.get("recipe");
            return requirements.isEmpty() && nested != null && nested.isJsonObject()
                    ? activeRecipe(nested.getAsJsonObject()) : null;
        }
        return null;
    }

    Map<JsonElement, Boolean> requirements(JsonObject recipe) {
        JsonElement list = recipe.get(key);
        if (list == null) {
            return Map.of();
        }
        if (!list.isJsonArray()) {
            return null;
        }
        Map<JsonElement, Boolean> unknown = new HashMap<>();
        for (JsonElement condition : list.getAsJsonArray()) {
            if (!require(condition, true, unknown)) {
                return null;
            }
        }
        return Map.copyOf(unknown);
    }

    private boolean require(JsonElement condition, boolean expected, Map<JsonElement, Boolean> unknown) {
        Boolean known = evaluate(condition);
        if (known != null) {
            return known == expected;
        }

        if (condition.isJsonObject()) {
            JsonObject object = condition.getAsJsonObject();
            String type = builtinType(object);
            if ("not".equals(type) && object.has("value")) {
                return require(object.get("value"), !expected, unknown);
            }
            if ((expected ? "and" : "or").equals(type) && isArray(object.get("values"))) {
                for (JsonElement child : object.getAsJsonArray("values")) {
                    if (!require(child, expected, unknown)) {
                        return false;
                    }
                }
                return true;
            }
        }
        Boolean previous = unknown.putIfAbsent(condition, expected);
        return previous == null || previous == expected;
    }

    private Boolean evaluate(JsonElement condition) {
        if (!condition.isJsonObject()) {
            return null;
        }
        JsonObject object = condition.getAsJsonObject();
        String type = builtinType(object);
        return switch (type) {
            case "true" -> true;
            case "false" -> false;
            case "mod_loaded" -> contains(mods, string(object.get("modid")));
            case "item_exists" -> contains(index.itemIds(), resourceId(string(object.get("item"))));
            case "tag_empty" -> tagEmpty(resourceId(string(object.get("tag"))));
            case "not" -> {
                Boolean value = object.has("value") ? evaluate(object.get("value")) : null;
                yield value == null ? null : !value;
            }
            case "and", "or" -> evaluateGroup(object.get("values"), type.equals("and"));
            default -> null;
        };
    }

    private Boolean evaluateGroup(JsonElement children, boolean and) {
        if (!isArray(children)) {
            return null;
        }
        boolean uncertain = false;
        for (JsonElement child : children.getAsJsonArray()) {
            Boolean value = evaluate(child);
            if (value == null) {
                uncertain = true;
            } else if (value != and) {
                return value;
            }
        }
        return uncertain ? null : and;
    }

    private Boolean tagEmpty(String tag) {
        if (tag == null || (!tags.contains(tag) && !tags.contains("#" + tag) && index.members(tag).isEmpty())) {
            return null;
        }
        return index.members(tag).isEmpty();
    }

    private String builtinType(JsonObject object) {
        String type = string(object.get("type"));
        return type != null && type.startsWith(key.equals("conditions") ? "forge:" : "neoforge:")
                ? ItemNames.path(type) : "";
    }

    private static boolean isArray(JsonElement element) {
        return element != null && element.isJsonArray();
    }

    private static Boolean contains(Set<String> values, String value) {
        return value == null || values.isEmpty() ? null : values.contains(value);
    }

    static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }

    static String resourceId(String name) {
        return name == null || name.contains(":") ? name : "minecraft:" + name;
    }
}
