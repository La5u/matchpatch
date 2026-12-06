package dev.lasu.compatlens.forge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import dev.lasu.compatlens.core.model.IngredientRef;
import dev.lasu.compatlens.core.model.ItemInfo;
import dev.lasu.compatlens.core.model.ModInfo;
import dev.lasu.compatlens.core.model.RecipeInfo;
import dev.lasu.compatlens.core.model.RegistrySnapshot;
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

public final class ForgeRegistryExtractor {
    private static final Logger LOGGER = LogUtils.getLogger();

    private ForgeRegistryExtractor() {}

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

        List<ItemInfo> items = ForgeRegistries.ITEMS.getEntries().stream()
                .map(entry -> itemInfo(entry.getKey().location(), entry.getValue(), tagsByItem))
                .sorted(Comparator.comparing(ItemInfo::id))
                .toList();
        List<RecipeInfo> recipes = server.getRecipeManager().getRecipes().stream()
                .map(recipe -> recipeInfo(server, recipe))
                .sorted(Comparator.comparing(RecipeInfo::id))
                .toList();

        return new RegistrySnapshot("1.20.1", "forge", "forge", Instant.now().toString(),
                mods, items, tags, recipes);
    }

    private static ItemInfo itemInfo(ResourceLocation id, Item item, Map<String, List<String>> tagsByItem) {
        ItemStack stack = item.getDefaultInstance();
        var food = stack.getFoodProperties(null);
        boolean edible = item.isEdible() || food != null;
        return new ItemInfo(id.toString(), id.getNamespace(), stack.getHoverName().getString(),
                edible, food == null ? 0 : food.getNutrition(),
                food == null ? 0 : food.getSaturationModifier(), item instanceof BlockItem,
                tagsByItem.getOrDefault(id.toString(), List.of()));
    }

    private static RecipeInfo recipeInfo(MinecraftServer server, Recipe<?> recipe) {
        ResourceLocation id = recipe.getId();
        String type = ForgeRegistries.RECIPE_SERIALIZERS.getKey(recipe.getSerializer()).toString();
        ItemStack result = recipe.getResultItem(server.registryAccess());
        Map<IngredientKey, Integer> counts = new LinkedHashMap<>();
        for (Ingredient ingredient : recipe.getIngredients()) {
            // Serializing the live ingredient keeps tag selectors from expanding into concrete items.
            readIngredient(ingredient.toJson(), counts);
        }
        List<IngredientRef> ingredients = counts.entrySet().stream()
                .map(entry -> new IngredientRef(entry.getKey().kind(), entry.getKey().value(), entry.getValue()))
                .toList();

        return new RecipeInfo(id.toString(), id.getNamespace(), type, itemId(result.getItem()), result.getCount(),
                ingredients, rawRecipe(server.getResourceManager(), id));
    }

    private static void readIngredient(JsonElement json, Map<IngredientKey, Integer> counts) {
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
}
