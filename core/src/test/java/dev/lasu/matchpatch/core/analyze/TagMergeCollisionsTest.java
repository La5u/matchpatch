package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.IngredientRef;
import dev.lasu.matchpatch.core.model.RecipeInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TagMergeCollisionsTest {
    @Test void dynamicResultCanOverlapAFixedResultWithoutCrashingScan() {
        var dynamic = new RecipeInfo("a:dynamic", "a", "a:custom", null, 0,
                List.of(new IngredientRef("item", "a:plank", 1)), null);
        var fixed = new RecipeInfo("a:fixed", "a", "a:custom", "a:stick", 1,
                List.of(new IngredientRef("tag", "minecraft:planks", 1)), null);
        var live = new RegistrySnapshot("1.20.1", "forge", "forge", "", List.of(), List.of(),
                Map.of(), List.of(dynamic, fixed));
        assertEquals(Set.of("a:dynamic", "a:fixed"), TagMergeCollisions.newClashes(live,
                new TagIndex(live), Map.of("a:plank", "minecraft:planks")));
    }
}
