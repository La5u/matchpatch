package dev.lasu.matchpatch.fabric;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import dev.lasu.matchpatch.core.analyze.BrokenTags;
import dev.lasu.matchpatch.core.model.FluidCatalog;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeJsonIngredients;
import dev.lasu.matchpatch.core.model.RecipeSources;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.slf4j.Logger;

/**
 * Read-only live registry scanner for Minecraft 26.2 on Fabric.
 * Uses {@link Recipe#CODEC} with registry serialization ops, extracts fixed results only,
 * preserves shaped slot multiplicity, and records warnings/skips for unknown or unserializable entries.
 */
public final class FabricRegistryScanner {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String AIR = "minecraft:air";

    public record ScanData(RegistrySnapshot snapshot, Map<String, List<String>> overrides) {}

    private record FixedResult(String itemId, int count) {
        static final FixedResult NONE = new FixedResult(AIR, 0);
    }

    private FabricRegistryScanner() {}

    /** Call on the server thread while the resource manager belongs to this scan. */
    public static ScanData scan(MinecraftServer server) {
        return new ScanData(extract(server), overrides(server));
    }

    /** Call on the server thread while the resource manager belongs to this scan. */
    public static Map<String, List<String>> overrides(MinecraftServer server) {
        String directory = "recipe";
        try {
            var stacks = server.getResourceManager().listResourceStacks(directory, path -> path.getPath().endsWith(".json"));
            return RecipeSources.overrides(directory, stacks, Resource::sourcePackId);
        } catch (RuntimeException e) {
            LOGGER.warn("Could not inspect recipe pack overrides", e);
            return Map.of();
        }
    }

    public static RegistrySnapshot extract(MinecraftServer server) {
        List<ModInfo> mods = FabricLoader.getInstance().getAllMods().stream()
                .map(mod -> mod.getMetadata())
                .map(mod -> new ModInfo(mod.getId(), mod.getName(), mod.getVersion().getFriendlyString()))
                .sorted(Comparator.comparing(ModInfo::modId))
                .toList();
        List<String> warnings = new ArrayList<>();
        List<String> skippedRecipes = new ArrayList<>();

        List<ItemInfo> items = BuiltInRegistries.ITEM.listElements()
                .map(holder -> safely("item", holder.key().identifier().toString(), warnings, () -> itemInfo(holder)))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(ItemInfo::id))
                .toList();

        Map<String, List<String>> tags = new TreeMap<>();
        BuiltInRegistries.ITEM.getTags().forEach(named -> tags.put(
                named.key().location().toString(),
                named.stream().map(holder -> itemId(holder.value())).sorted().toList()));

        ResourceManager resources = server.getResourceManager();
        RegistryAccess registries = server.registryAccess();
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        List<RecipeInfo> recipes = server.getRecipeManager().getRecipes().stream()
                .map(holder -> extractRecipe(holder, ops, resources, skippedRecipes, warnings))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(RecipeInfo::id))
                .toList();

        Map<String, List<String>> nestedTags = new TreeMap<>();
        var broken = brokenTags(server, items, warnings, nestedTags);
        return new RegistrySnapshot("26.2", "fabric", "c", Instant.now().toString(),
                mods, items, tags, recipes, skippedRecipes, warnings, broken, nestedTags, fluids(warnings));
    }

    private static FluidCatalog fluids(List<String> warnings) {
        var registry = BuiltInRegistries.FLUID;
        var buckets = new java.util.TreeMap<String, String>();
        for (var entry : registry.entrySet()) {
            String id = entry.getKey().identifier().toString();
            String icon = safely("fluid bucket", id, warnings, () -> itemId(entry.getValue().getBucket()));
            buckets.put(id, icon == null ? "minecraft:air" : icon);
        }
        var tags = new java.util.TreeMap<String, List<String>>();
        registry.getTags().forEach(pair -> tags.put(pair.key().location().toString(),
                pair.stream().map(holder -> registry.getKey(holder.value()).toString()).sorted().toList()));
        return new FluidCatalog(buckets, tags);
    }

    private static RecipeInfo extractRecipe(
            RecipeHolder<?> holder,
            com.mojang.serialization.DynamicOps<JsonElement> ops,
            ResourceManager resources,
            List<String> skippedRecipes,
            List<String> warnings) {
        String id = "<unknown>";
        try {
            Identifier identifier = holder.id().identifier();
            id = identifier.toString();
            Recipe<?> recipe = holder.value();
            var encoded = Recipe.CODEC.encodeStart(ops, recipe);
            if (encoded.error().isPresent() || encoded.result().isEmpty() || !encoded.result().get().isJsonObject()) {
                String reason = encoded.error().map(e -> e.message()).orElse("non-object codec output");
                skippedRecipes.add(id);
                String warning = "Skipped recipe " + id + " during the registry scan (" + reason + ")";
                LOGGER.warn(warning);
                warnings.add(warning);
                return null;
            }
            JsonObject encodedJson = encoded.result().get().getAsJsonObject();
            String type = resolveType(recipe, encodedJson);
            if (type == null) {
                skippedRecipes.add(id);
                String warning = "Skipped recipe " + id + " during the registry scan (unregistered recipe serializer)";
                LOGGER.warn(warning);
                warnings.add(warning);
                return null;
            }
            FixedResult result = extractFixedResult(encodedJson);
            List<IngredientRef> ingredients = RecipeJsonIngredients.fallback(List.of(), encodedJson.toString());
            String rawJson = readRecipeJson(resources, identifier);
            return new RecipeInfo(id, identifier.getNamespace(), type, result.itemId(), result.count(),
                    ingredients, rawJson);
        } catch (RuntimeException | LinkageError error) {
            skippedRecipes.add(id);
            recordWarning("recipe", id, warnings, error);
            return null;
        }
    }

    private static String resolveType(Recipe<?> recipe, JsonObject encodedJson) {
        Identifier serializerKey = BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer());
        if (serializerKey != null) {
            return serializerKey.toString();
        }
        String fromJson = stringValue(encodedJson.get("type"));
        return fromJson == null || fromJson.isBlank() ? null : qualify(fromJson);
    }

    /** Extracts a fixed item output from encoded Recipe.CODEC JSON. Dynamic/special recipes return NONE. */
    private static FixedResult extractFixedResult(JsonObject encodedJson) {
        JsonElement result = encodedJson.get("result");
        if (result == null || result.isJsonNull()) {
            return FixedResult.NONE;
        }
        if (result.isJsonPrimitive() && result.getAsJsonPrimitive().isString()) {
            String item = qualify(result.getAsString());
            return item.isBlank() || AIR.equals(item) ? FixedResult.NONE : new FixedResult(item, 1);
        }
        if (result.isJsonObject()) {
            JsonObject stack = result.getAsJsonObject();
            String item = stringValue(stack.get("id"));
            if (item == null) {
                item = stringValue(stack.get("item"));
            }
            if (item == null || item.isBlank()) {
                return FixedResult.NONE;
            }
            String qualified = qualify(item);
            if (AIR.equals(qualified)) {
                return FixedResult.NONE;
            }
            int count = 1;
            JsonElement countEl = stack.get("count");
            if (countEl != null && countEl.isJsonPrimitive() && countEl.getAsJsonPrimitive().isNumber()) {
                count = countEl.getAsInt();
            }
            return count <= 0 ? FixedResult.NONE : new FixedResult(qualified, count);
        }
        return FixedResult.NONE;
    }

    private static <T> T safely(String kind, String id, List<String> warnings, Supplier<T> extract) {
        try {
            return Objects.requireNonNull(extract.get(), "No registry entry");
        } catch (RuntimeException | LinkageError error) {
            recordWarning(kind, id, warnings, error);
            return null;
        }
    }

    private static void recordWarning(String kind, String id, List<String> warnings, Throwable error) {
        String warning = "Skipped " + kind + " " + id + " during the registry scan";
        LOGGER.warn(warning, error);
        warnings.add(warning + " (" + error.getClass().getSimpleName() + ")");
    }

    private static ItemInfo itemInfo(Holder.Reference<Item> holder) {
        Identifier id = holder.key().identifier();
        Item item = holder.value();
        ItemStack stack = item.getDefaultInstance();
        var food = stack.get(DataComponents.FOOD);
        List<String> tags = holder.tags().map(tag -> tag.location().toString()).sorted().toList();
        return new ItemInfo(id.toString(), id.getNamespace(), stack.getHoverName().getString(),
                food != null, food == null ? 0 : food.nutrition(),
                food == null ? 0 : food.saturation(), item instanceof BlockItem, tags,
                stack.getMaxStackSize());
    }

    private static String itemId(Item item) {
        Identifier key = BuiltInRegistries.ITEM.getKey(item);
        return key == null ? AIR : key.toString();
    }

    private static String qualify(String id) {
        return id.indexOf(':') < 0 ? "minecraft:" + id : id;
    }

    private static String stringValue(JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString() : null;
    }

    private static String readRecipeJson(ResourceManager resources, Identifier id) {
        var resource = resources.getResource(id.withPath(path -> "recipe/" + path + ".json"));
        if (resource.isEmpty()) {
            return null;
        }
        try (var stream = resource.get().open()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Could not read the pack resource for recipe {}", id, e);
            return null;
        }
    }

    /** Item tags Minecraft refused to load because a required entry is missing, with their entries. */
    private static Map<String, List<String>> brokenTags(MinecraftServer server, List<ItemInfo> items,
                                                        List<String> warnings, Map<String, List<String>> nestedTags) {
        try {
            String folder = "tags/item";
            Map<String, List<String>> files = new HashMap<>();
            server.getResourceManager().listResourceStacks(folder, path -> path.getPath().endsWith(".json"))
                    .forEach((location, stack) -> {
                        String path = location.getPath();
                        String tag = location.getNamespace() + ":"
                                + path.substring(folder.length() + 1, path.length() - ".json".length());
                        List<String> raw = new ArrayList<>();
                        for (var resource : stack) {
                            try (var reader = resource.openAsReader()) {
                                raw.add(reader.lines().collect(Collectors.joining("\n")));
                            } catch (Exception ignored) {
                                // Minecraft skips unreadable files too.
                            }
                        }
                        files.put(tag, raw);
                    });
            var itemIds = new HashSet<String>();
            items.forEach(item -> itemIds.add(item.id()));
            return BrokenTags.find(files, itemIds, nestedTags);
        } catch (RuntimeException e) {
            nestedTags.clear();
            warnings.add("Could not check for broken item tags: " + e.getMessage());
            return Map.of();
        }
    }
}
