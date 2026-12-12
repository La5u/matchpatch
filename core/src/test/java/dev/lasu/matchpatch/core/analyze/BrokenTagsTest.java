package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrokenTagsTest {
    // Pam's food extended ships c:salt -> #c:salt/salt -> pamhc2foodcore:saltitem without requiring Pam's core.
    private static final Map<String, List<String>> FILES = Map.of(
            "c:salt", List.of("{\"values\":[\"#c:salt/salt\"]}"),
            "c:salt/salt", List.of("{\"values\":[\"pamhc2foodcore:saltitem\"]}"),
            "c:eggs", List.of("{\"values\":[\"minecraft:egg\",{\"id\":\"missing:egg\",\"required\":false}]}"),
            "c:old", List.of("{\"values\":[\"missing:thing\"]}", "{\"replace\":true,\"values\":[\"minecraft:egg\"]}"),
            "c:ours", List.of("{\"values\":[\"missing:thing\"]}",
                    "{\"replace\":true,\"" + BrokenTags.MARKER + "\":true,\"values\":[]}"));

    @Test void inspectNestedTagDeclarationsRespectsReplacement() {
        var nested = new java.util.HashMap<String, java.util.List<String>>();
        BrokenTags.find(java.util.Map.of("a:wood", java.util.List.of(
                "{\"values\":[\"#a:removed\"]}",
                "{\"replace\":true,\"values\":[\"#b:planks\",\"b:oak\"]}")), java.util.Set.of("b:oak"), nested);
        assertEquals(java.util.List.of("#b:planks"), nested.get("a:wood"));
    }

    @Test
    void findsTagsBrokenDirectlyOrThroughNestedTags() {
        var broken = BrokenTags.find(FILES, Set.of("minecraft:egg", "butchery:salt"));
        assertEquals(Set.of("c:salt", "c:salt/salt", "c:ours"), broken.keySet());
        assertEquals(List.of("#c:salt/salt"), broken.get("c:salt"));
    }

    @Test
    void addingToABrokenTagRepairsItAndItsNestedTags() throws Exception {
        var broken = BrokenTags.find(FILES, Set.of("minecraft:egg", "butchery:salt"));
        var snapshot = new RegistrySnapshot("1.21.1", "neoforge", "c", "2026-12-10T00:00:00Z", List.of(), List.of(),
                Map.of(), List.of(), List.of(), List.of(), broken);
        var plan = new PatchPlan("1.21.1", "neoforge", "t",
                List.of(new PatchPlan.TagAddition("c:salt", List.of("butchery:salt"))), List.of(), List.of());
        var files = DatapackExporter.export(snapshot, plan);
        String salt = files.get("data/c/tags/item/salt.json");
        assertTrue(salt.contains("\"replace\": true") && salt.contains("#c:salt/salt") && salt.contains("butchery:salt"), salt);
        String nested = files.get("data/c/tags/item/salt/salt.json");
        assertTrue(nested.contains("\"replace\": true") && nested.contains("\"required\": false"), nested);
        assertFalse(files.containsKey("data/c/tags/item/ours.json"));
    }
}
