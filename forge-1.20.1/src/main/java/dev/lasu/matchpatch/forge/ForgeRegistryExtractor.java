package dev.lasu.matchpatch.forge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.model.FluidCatalog;
import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.ModInfo;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RecipeJsonIngredients;
import dev.lasu.matchpatch.core.model.RecipeSources;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.tags.ITag;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class ForgeRegistryExtractor {
    private static final Logger LOGGER = LogUtils.getLogger();

    private ForgeRegistryExtractor() {}

    /** Call on the server thread while the resource manager belongs to this scan. */
    public static Map<String, List<String>> overrides(MinecraftServer server) {
        String directory = "recipes";
        try {
            var stacks = server.getResourceManager().listResourceStacks(directory, path -> path.getPath().endsWith(".json"));
            return RecipeSources.overrides(directory, stacks, resource -> resource.sourcePackId());
        } catch (RuntimeException e) {
            LOGGER.warn("Could not inspect recipe pack overrides", e);
            return Map.of();
        }
    }

    public static RegistrySnapshot extract(MinecraftServer server) {
        List<ModInfo> mods = ModList.get().getMods().stream()
                .map(mod -> new ModInfo(mod.getModId(), mod.getDisplayName(), mod.getVersion().toString()))
                .sorted(Comparator.comparing(ModInfo::modId))
                .toList();

        Map<String, List<String>> tags = new LinkedHashMap<>();
        Map<String, List<String>> tagsByItem = new HashMap<>();
        ForgeRegistries.ITEMS.tags().stream()
                .filter(ITag::isBound)
                .sorted(Comparator.comparing(tag -> tag.getKey().location().toString()))
                .forEach(tag -> {
                    String name = tag.getKey().location().toString();
                    List<String> members = tag.stream().map(ForgeRegistryExtractor::itemId).sorted().toList();
                    tags.put(name, members);
                    for (String member : members) {
                        tagsByItem.computeIfAbsent(member, ignored -> new ArrayList<>()).add(name);
                    }
                });

        List<String> warnings = new ArrayList<>();
        List<String> skippedRecipes = new ArrayList<>();
        List<ItemInfo> items = ForgeRegistries.ITEMS.getEntries().stream()
                .map(entry -> safely("item", entry.getKey().location().toString(), warnings,
                        () -> itemInfo(entry.getKey().location(), entry.getValue(), tagsByItem)))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(ItemInfo::id))
                .toList();
        List<RecipeInfo> recipes = server.getRecipeManager().getRecipes().stream()
                .map(recipe -> extractRecipe(server, recipe, skippedRecipes, warnings))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(RecipeInfo::id))
                .toList();

        Map<String, List<String>> nestedTags = new java.util.TreeMap<>();
        var broken = brokenTags(server, items, warnings, nestedTags);
        return new RegistrySnapshot("1.20.1", "forge", "forge", Instant.now().toString(),
                mods, items, tags, recipes, skippedRecipes, warnings, broken, nestedTags, fluids(warnings));
    }

    private static FluidCatalog fluids(List<String> warnings) {
        var registry = BuiltInRegistries.FLUID;
        var buckets = new java.util.TreeMap<String, String>();
        for (var entry : registry.entrySet()) {
            String id = entry.getKey().location().toString();
            String icon = safely("fluid bucket", id, warnings, () -> itemId(entry.getValue().getBucket()));
            buckets.put(id, icon == null ? "minecraft:air" : icon);
        }
        var tags = new java.util.TreeMap<String, List<String>>();
        registry.getTags().forEach(pair -> tags.put(pair.getFirst().location().toString(),
                pair.getSecond().stream().map(holder -> registry.getKey(holder.value()).toString()).sorted().toList()));
        return new FluidCatalog(buckets, tags);
    }

    private static RecipeInfo extractRecipe(MinecraftServer server, Recipe<?> recipe,
                                            List<String> skippedRecipes, List<String> warnings) {
        String id = "<unknown>";
        try {
            id = Objects.toString(recipe.getId(), id);
            return Objects.requireNonNull(recipeInfo(server, recipe), "No recipe snapshot");
        } catch (RuntimeException | LinkageError error) {
            skippedRecipes.add(id);
            recordWarning("recipe", id, warnings, error);
            return null;
        }
    }

    private static <T> T safely(String kind, String id, List<String> warnings, java.util.function.Supplier<T> extract) {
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

    private static ItemInfo itemInfo(ResourceLocation id, Item item, Map<String, List<String>> tagsByItem) {
        ItemStack stack = item.getDefaultInstance();
        var food = stack.getFoodProperties(null);
        boolean edible = item.isEdible() || food != null;
        return new ItemInfo(id.toString(), id.getNamespace(), stack.getHoverName().getString(),
                edible, food == null ? 0 : food.getNutrition(),
                food == null ? 0 : food.getSaturationModifier(), item instanceof BlockItem,
                tagsByItem.getOrDefault(id.toString(), List.of()), stack.getMaxStackSize());
    }

    private static RecipeInfo recipeInfo(MinecraftServer server, Recipe<?> recipe) {
        ResourceLocation id = recipe.getId();
        String type = ForgeRegistries.RECIPE_SERIALIZERS.getKey(recipe.getSerializer()).toString();
        ItemStack result = recipe.getResultItem(server.registryAccess());
        Map<IngredientKey, Integer> counts = new LinkedHashMap<>();
        var liveIngredients = recipe.getIngredients();
        if (liveIngredients != null) {
            for (Ingredient ingredient : liveIngredients) {
                if (ingredient != null) {
                    // Serializing the live ingredient preserves tag selectors.
                    readIngredient(ingredient.toJson(), counts);
                }
            }
        }
        List<IngredientRef> ingredients = counts.entrySet().stream()
                .map(entry -> new IngredientRef(entry.getKey().kind(), entry.getKey().value(), entry.getValue()))
                .toList();

        String rawJson = rawRecipe(server.getResourceManager(), id);
        return new RecipeInfo(id.toString(), id.getNamespace(), type, itemId(result.getItem()), result.getCount(),
                RecipeJsonIngredients.fallback(ingredients, rawJson), rawJson);
    }

    private static void readIngredient(JsonElement json, Map<IngredientKey, Integer> counts) {
        if (json == null) {
            return;
        }
        if (json.isJsonArray()) {
            json.getAsJsonArray().forEach(child -> readIngredient(child, counts));
        } else if (json.isJsonObject()) {
            JsonObject object = json.getAsJsonObject();
            readIngredientRef(object, "item", counts);
            readIngredientRef(object, "tag", counts);
        }
    }

    private static void readIngredientRef(JsonObject object, String kind, Map<IngredientKey, Integer> counts) {
        JsonElement element = object.get(kind);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            return;
        }
        ResourceLocation value = ResourceLocation.tryParse(element.getAsString());
        if (value != null) {
            JsonElement count = object.get("count");
            int amount = count != null && count.isJsonPrimitive() && count.getAsJsonPrimitive().isNumber()
                    ? Math.max(1, count.getAsInt()) : 1;
            counts.merge(new IngredientKey(kind, value.toString()), amount, Integer::sum);
        }
    }

    private static String rawRecipe(ResourceManager resources, ResourceLocation id) {
        ResourceLocation path = new ResourceLocation(id.getNamespace(), "recipes/" + id.getPath() + ".json");
        var resource = resources.getResource(path);
        if (resource.isEmpty()) {
            return null;
        }
        try (var input = resource.get().open()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Could not read the recipe resource {}", path, e);
            return null;
        }
    }

    private static String itemId(Item item) {
        return ForgeRegistries.ITEMS.getKey(item).toString();
    }

    private record IngredientKey(String kind, String value) {}

    /** Item tags Minecraft refused to load because a required entry is missing, with their entries. */
    private static Map<String, List<String>> brokenTags(MinecraftServer server, List<ItemInfo> items,
                                                        List<String> warnings, Map<String, List<String>> nestedTags) {
        try {
            String folder = "tags/items";
            Map<String, List<String>> files = new java.util.HashMap<>();
            server.getResourceManager().listResourceStacks(folder, path -> path.getPath().endsWith(".json"))
                    .forEach((location, stack) -> {
                        String path = location.getPath();
                        String tag = location.getNamespace() + ":"
                                + path.substring(folder.length() + 1, path.length() - ".json".length());
                        List<String> raw = new ArrayList<>();
                        for (var resource : stack) {
                            try (var reader = resource.openAsReader()) {
                                raw.add(reader.lines().collect(java.util.stream.Collectors.joining("\n")));
                            } catch (Exception e) {
                                // Minecraft skips unreadable files too.
                            }
                        }
                        files.put(tag, raw);
                    });
            var itemIds = new java.util.HashSet<String>();
            items.forEach(item -> itemIds.add(item.id()));
            return dev.lasu.matchpatch.core.analyze.BrokenTags.find(files, itemIds, nestedTags);
        } catch (RuntimeException e) {
            nestedTags.clear();
            warnings.add("Could not check for broken item tags: " + e);
            return Map.of();
        }
    }
}
