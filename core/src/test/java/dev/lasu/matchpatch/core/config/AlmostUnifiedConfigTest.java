package dev.lasu.matchpatch.core.config;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AlmostUnifiedConfigTest {
    private static final String UNIFY = AlmostUnifiedConfig.UNIFY_FILE;
    private static final String MATERIALS = AlmostUnifiedConfig.MATERIALS_FILE;
    @TempDir Path config;

    @Test
    void editsTheCamelCaseFileAndKeepsUnknownFieldsInOrder() throws Exception {
        write(UNIFY, """
                {"first":null,"modPriorities":["minecraft","create"],"priorityOverrides":{"a":1.0,"b":"<&>"},
                 "ignoredTags":["forge:ores"],"ignoredItems":["minecraft:dirt"]}
                """);
        assertEquals(new AlmostUnifiedState(true, true, List.of("minecraft", "create"), List.of("forge:ores"),
                List.of("minecraft:dirt")), AlmostUnifiedConfig.read(config, true));

        apply(List.of("create", "minecraft"), null);
        assertEquals("""
                {
                  "first": null,
                  "modPriorities": [
                    "create",
                    "minecraft"
                  ],
                  "priorityOverrides": {
                    "a": 1.0,
                    "b": "<&>"
                  },
                  "ignoredTags": [
                    "forge:ores"
                  ],
                  "ignoredItems": [
                    "minecraft:dirt"
                  ]
                }
                """, text(UNIFY));
    }

    @Test
    void usesTheMaterialsFileOverALeftoverUnifyFile() throws Exception {
        String old = "{\"modPriorities\":[\"old\"]}";
        write(UNIFY, old);
        write(MATERIALS, """
                {"mod_priorities":["minecraft"],"ignored_tags":["c:ores"],"ignored_items":["minecraft:dirt"]}
                """);
        assertEquals(new AlmostUnifiedState(true, true, List.of("minecraft"), List.of("c:ores"),
                List.of("minecraft:dirt")), AlmostUnifiedConfig.read(config, true));
        apply(List.of("create"), List.of("c:gems"));
        assertJson("""
                {"mod_priorities":["create"],"ignored_tags":["c:gems"],"ignored_items":["minecraft:dirt"]}
                """, MATERIALS);
        assertEquals(old, text(UNIFY));
    }

    @Test
    void preservesTheKeyStyleAlreadyInTheFile() throws Exception {
        write(UNIFY, "{\"mod_priorities\":[\"a\"]}");
        apply(List.of("b"), List.of("c:ores"));
        assertJson("{\"mod_priorities\":[\"b\"],\"ignored_tags\":[\"c:ores\"]}", UNIFY);

        write(MATERIALS, "{}");
        apply(List.of("b"), null);
        assertJson("{\"mod_priorities\":[\"b\"]}", MATERIALS);
    }

    @Test
    void createsUnifyJsonWithCamelCaseKeys() throws Exception {
        assertEquals(new AlmostUnifiedState(false, false, List.of(), List.of(), List.of()),
                AlmostUnifiedConfig.read(config, false));
        AlmostUnifiedConfig.applyEdits(config, AlmostUnifiedEdits.empty());
        assertFalse(Files.exists(config.resolve(UNIFY)));
        apply(List.of("minecraft"), null);
        assertJson("{\"modPriorities\":[\"minecraft\"]}", UNIFY);
    }

    @Test
    void separatesUnchangedFromCleared() throws Exception {
        assertTrue(new AlmostUnifiedEdits(null, null).isEmpty());
        assertFalse(new AlmostUnifiedEdits(null, List.of()).isEmpty());
        write(UNIFY, "{\"modPriorities\":[\"a\"],\"ignoredTags\":[\"b\"]}");
        apply(null, List.of());
        assertJson("{\"modPriorities\":[\"a\"],\"ignoredTags\":[]}", UNIFY);
    }

    @Test
    void leavesUnchangedAndMalformedFilesAlone() throws Exception {
        String compact = "{\"modPriorities\":[\"a\"]}";
        write(UNIFY, compact);
        apply(List.of("a"), null);
        assertEquals(compact, text(UNIFY));
        for (String broken : List.of("{\"modPriorities\":[", "[]", "")) {
            write(UNIFY, broken);
            assertThrows(IOException.class, () -> AlmostUnifiedConfig.read(config, true));
            assertThrows(IOException.class, () -> apply(List.of("b"), null));
            assertEquals(broken, text(UNIFY));
        }
    }

    private void apply(List<String> priorities, List<String> tags) throws IOException {
        AlmostUnifiedConfig.applyEdits(config, new AlmostUnifiedEdits(priorities, tags));
    }

    private void assertJson(String expected, String name) throws IOException {
        assertEquals(JsonParser.parseString(expected), JsonParser.parseString(text(name)));
    }

    private void write(String name, String text) throws IOException {
        Path file = config.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private String text(String name) throws IOException {
        return Files.readString(config.resolve(name));
    }
}
