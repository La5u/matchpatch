package dev.lasu.matchpatch.core.model;

import com.google.gson.Gson;
import dev.lasu.matchpatch.core.analyze.GapAnalyzer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class DemoSnapshotFactoryTest {
    @ParameterizedTest
    @CsvSource({"1.20.1, forge, forge", "1.21.1, neoforge, c"})
    void demoMatchesRegistryContract(String version, String loader, String tagNamespace) {
        RegistrySnapshot snapshot = DemoSnapshotFactory.create(version);
        assertEquals(version, snapshot.mcVersion());
        assertEquals(loader, snapshot.loader());
        assertEquals(tagNamespace, snapshot.tagNamespace());
        assertDoesNotThrow(() -> Instant.parse(snapshot.generatedAt()));

        Set<String> mods = snapshot.mods().stream().map(ModInfo::name).collect(Collectors.toSet());
        assertTrue(mods.containsAll(Set.of("Aquaculture 2", "Tide", "Farmer's Delight",
                "[Let's Do] Bakery", "Biomes O' Plenty", "Macaw's Furniture")));
        assertTrue(snapshot.recipes().stream().anyMatch(recipe -> recipe.ingredients().stream()
                .anyMatch(ingredient -> ingredient.value().equals("minecraft:cod"))));

        Gson gson = new Gson();
        assertEquals(snapshot, gson.fromJson(gson.toJson(snapshot), RegistrySnapshot.class));
        assertEquals(version, gson.toJsonTree(snapshot).getAsJsonObject().get("mcVersion").getAsString());
        assertTrue(gson.toJsonTree(snapshot.items().get(0)).getAsJsonObject().has("isBlockItem"));
    }

    @ParameterizedTest
    @CsvSource({"1.20.1, forge:raw_fishes", "1.21.1, c:foods/raw_fish"})
    void demoExercisesTheFullAudit(String version, String rawFishTag) {
        var audit = GapAnalyzer.analyze(DemoSnapshotFactory.create(version));

        assertTrue(audit.untaggedLookalikes().stream().anyMatch(finding ->
                finding.itemId().equals("aquaculture:atlantic_cod")
                        && finding.suggestedTag().equals(rawFishTag)));
        assertTrue(audit.hardcodedRecipes().stream().anyMatch(finding ->
                finding.recipeId().equals("farmersdelight:cooking/fish_stew")
                        && finding.hardcodedItem().equals("minecraft:cod")
                        && finding.suggestedTag().equals(rawFishTag)));
        assertTrue(audit.duplicateGroups().stream().anyMatch(group -> group.normalizedName().equals("dough")));
        assertEquals(0, audit.woodMatrix().coverage().get("biomesoplenty:mahogany").get("mcwfurnitures"));
        assertEquals(4, audit.woodMatrix().coverage().get("minecraft:oak").get("mcwfurnitures"));
    }
}
