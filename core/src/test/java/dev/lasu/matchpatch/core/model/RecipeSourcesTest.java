package dev.lasu.matchpatch.core.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RecipeSourcesTest {
    private record Source(String pack) {}

    @Test void preservesPackOrderAndNestedIdsInBothVersions() {
        var layers = List.of(new Source("vanilla"), new Source("addon"), new Source("file/my-fix"));
        for (String folder : List.of("recipes", "recipe")) {
            var stacks = Map.of(
                    "a:" + folder + "/tools/axe.json", layers,
                    "b:" + folder + "/tools/axe.json", layers.subList(0, 2),
                    "a:" + folder + "/ordinary.json", layers.subList(0, 1),
                    "a:" + folder + "/.json", layers,
                    "a:" + folder + "/tools/axe.json.mcmeta", layers,
                    "a:tags/item/axe.json", layers);
            assertEquals(Map.of("a:tools/axe", List.of("vanilla", "addon", "file/my-fix"),
                            "b:tools/axe", List.of("vanilla", "addon")),
                    RecipeSources.overrides(folder, stacks, Source::pack));
        }
    }

    @Test void skipsSingleSourcesAndKeepsRepeatedPackNames() {
        var stacks = Map.of("a:recipe/unique.json", List.of("single"),
                "b:recipe/overlap.json", List.of("mod_resources", "mod_resources", "pack"));
        assertEquals(Map.of("b:overlap", List.of("mod_resources", "mod_resources", "pack")),
                RecipeSources.overrides("recipe", stacks, name -> {
                    if ("single".equals(name)) throw new AssertionError("Unnecessary lookup");
                    return name;
                }));
    }
}
