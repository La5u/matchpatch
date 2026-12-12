package dev.lasu.matchpatch.core.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinecraftVersionTest {
    @Test
    void definesExplicitProfilesForLegacyAnd26_2Formats() {
        var v120 = MinecraftVersion.of("1.20.1");
        assertEquals("recipes", v120.recipes);
        assertEquals("tags/items", v120.itemTags);
        assertEquals("item", v120.stackId);
        assertFalse(v120.stringIngredients);
        var pack120 = new JsonObject();
        v120.packFormat(pack120);
        assertEquals(15, pack120.get("pack_format").getAsInt());
        assertFalse(pack120.has("min_format"));

        var v121 = MinecraftVersion.of("1.21.1");
        assertEquals("recipe", v121.recipes);
        assertEquals("tags/item", v121.itemTags);
        assertEquals("id", v121.stackId);
        assertFalse(v121.stringIngredients);
        var pack121 = new JsonObject();
        v121.packFormat(pack121);
        assertEquals(48, pack121.get("pack_format").getAsInt());
        assertFalse(pack121.has("min_format"));

        var v262 = MinecraftVersion.of("26.2");
        assertEquals("recipe", v262.recipes);
        assertEquals("tags/item", v262.itemTags);
        assertEquals("id", v262.stackId);
        assertTrue(v262.stringIngredients);
        var pack262 = new JsonObject();
        v262.packFormat(pack262);
        assertFalse(pack262.has("pack_format"));
        var expected = new JsonArray();
        expected.add(107);
        expected.add(1);
        assertEquals(expected, pack262.get("min_format"));
        assertEquals(expected, pack262.get("max_format"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"1.19.2", "1.21.4", "26.1", "26.3"})
    void rejectsUnknownMinecraftVersions(String version) {
        assertThrows(IllegalArgumentException.class, () -> MinecraftVersion.of(version));
    }
}
