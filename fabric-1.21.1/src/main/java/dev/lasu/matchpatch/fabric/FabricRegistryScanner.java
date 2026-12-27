package dev.lasu.matchpatch.fabric;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.recipe.v1.ingredient.FabricIngredient;
import org.slf4j.Logger;

public final class FabricRegistryScanner {
    private static final Logger LOGGER = LogUtils.getLogger();

    private FabricRegistryScanner() {}

    /** Call on the server thread while the resource manager belongs to this scan. */
    public static Map<String, List<String>> overrides(MinecraftServer server) {
        String directory = "recipe";
        try {
            var stacks = server.getResourceManager().listResourceStacks(directory, path -> path.getPath().endsWith(".json"));
            return RecipeSources.overrides(directory, stacks, resource -> resource.sourcePackId());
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
        List<ItemInfo> items = BuiltInRegistries.ITEM.holders()
                .map(holder -> safely("item", holder.key().location().toString(), warnings, () -> itemInfo(holder)))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(ItemInfo::id))
                .toList();
        Map<String, List<String>> tags = new TreeMap<>();
        BuiltInRegistries.ITEM.getTags().forEach(entry -> tags.put(
                entry.getFirst().location().toString(),
                entry.getSecond().stream().map(holder -> itemId(holder.value())).sorted().toList()));

        ResourceManager resources = server.getResourceManager();
        RegistryAccess registries = server.registryAccess();
        List<RecipeInfo> recipes = server.getRecipeManager().getRecipes().stream()
                .map(holder -> extractRecipe(holder, registries, resources, skippedRecipes, warnings))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(RecipeInfo::id))
                .toList();

        Map<String, List<String>> nestedTags = new java.util.TreeMap<>();
        var broken = brokenTags(server, items, warnings, nestedTags);
        return new RegistrySnapshot("1.21.1", "fabric", "c", Instant.now().toString(),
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

    private static RecipeInfo extractRecipe(RecipeHolder<?> holder, RegistryAccess registries, ResourceManager resources,
                                            List<String> skippedRecipes, List<String> warnings) {
        String id = "<unknown>";
        try {
            id = Objects.toString(holder.id(), id);
            return Objects.requireNonNull(recipeInfo(holder, registries, resources), "No recipe snapshot");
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

    private static ItemInfo itemInfo(Holder.Reference<Item> holder) {
        ResourceLocation id = holder.key().location();
        Item item = holder.value();
        ItemStack stack = item.getDefaultInstance();
        var food = stack.get(DataComponents.FOOD);
        List<String> tags = holder.tags().map(tag -> tag.location().toString()).sorted().toList();
        return new ItemInfo(id.toString(), id.getNamespace(), stack.getHoverName().getString(),
                food != null, food == null ? 0 : food.nutrition(),
                food == null ? 0 : food.saturation(), item instanceof BlockItem, tags,
                stack.getMaxStackSize());
    }

    private static RecipeInfo recipeInfo(
            RecipeHolder<?> holder, RegistryAccess registries, ResourceManager resources) {
        ResourceLocation id = holder.id();
        var recipe = holder.value();
        ItemStack result = recipe.getResultItem(registries);
        List<IngredientRef> ingredients = new ArrayList<>();
        var liveIngredients = recipe.getIngredients();
        if (liveIngredients != null) {
            liveIngredients.stream().filter(Objects::nonNull).forEach(ingredient -> addIngredient(ingredient, registries, ingredients));
        }

        // The serializer ID is the recipe's "type" in data packs.
        ResourceLocation type = BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer());
        String rawJson = readRecipeJson(resources, id);
        return new RecipeInfo(id.toString(), id.getNamespace(), type.toString(), itemId(result.getItem()),
                result.getCount(), RecipeJsonIngredients.fallback(ingredients, rawJson), rawJson);
    }

    private static void addIngredient(Ingredient ingredient, RegistryAccess registries, List<IngredientRef> ingredients) {
        var custom = ((FabricIngredient) (Object) ingredient).getCustomIngredient();
        if (custom != null) {
            ingredients.add(new IngredientRef("custom", custom.getSerializer().getIdentifier().toString(), 1));
            return;
        }
        if (ingredient.isEmpty()) {
            return;
        }
        // The codec preserves tag keys. Expanding getItems() alone would misclassify tags as literal items.
        var encoded = Ingredient.CODEC.encodeStart(registries.createSerializationContext(JsonOps.INSTANCE), ingredient).result();
        if (encoded.isPresent()) {
            var json = new JsonObject();
            json.add("ingredient", encoded.get());
            ingredients.addAll(RecipeJsonIngredients.fallback(List.of(), json.toString()));
        } else {
            for (ItemStack stack : ingredient.getItems()) {
                ingredients.add(new IngredientRef("item", itemId(stack.getItem()), stack.getCount()));
            }
        }
    }

    private static String itemId(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private static String readRecipeJson(ResourceManager resources, ResourceLocation id) {
        var resource = resources.getResource(id.withPath(path -> "recipe/" + path + ".json"));
        if (resource.isEmpty()) {
            // Recipes added directly to the live manager may have no pack resource.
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
