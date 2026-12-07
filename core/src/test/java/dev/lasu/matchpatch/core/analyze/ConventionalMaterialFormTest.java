package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConventionalMaterialFormTest {
    @ParameterizedTest
    @ValueSource(strings = {"forge", "c"})
    void assignsEveryConventionalFormAndCombinesOreHostVariants(String namespace) {
        List<ItemInfo> items = new ArrayList<>();
        for (String mod : List.of("a", "b")) {
            for (String form : List.of("ingot", "nugget", "dust", "plate", "rod", "gear", "gem", "block")) {
                items.add(item(mod, "cobalt_" + form, form.equals("block")));
            }
            items.add(item(mod, mod.equals("a") ? "cobalt_ore" : "deepslate_cobalt_ore", true));
            items.add(item(mod, "raw_cobalt", false));
        }
        var groups = DuplicateNameDetector.detect(snapshot(namespace, items, Map.of()));
        var tags = groups.stream().map(DuplicateGroup::suggestedTag).collect(Collectors.toSet());
        var expected = Set.of("ingots", "nuggets", "dusts", "plates", "rods", "gears", "gems",
                "ores", "storage_blocks", "raw_materials").stream().map(form -> namespace + ":" + form + "/cobalt")
                .collect(Collectors.toSet());
        assertEquals(expected, tags);
        assertTrue(groups.stream().allMatch(group -> group.items().size() == 2));
    }

    @Test
    void onlySuggestsSingletonFormsWithCorroborationAndKeepsFoodAndDecorSeparate() {
        var items = List.of(item("a", "steel_ingot", false), item("a", "steel_block", true),
                item("a", "marble_block", true), item("a", "glowstone_ore", true),
                new ItemInfo("a:chicken_nugget", "a", "Chicken Nugget", true, 1, 0, false, List.of()));
        var snapshot = snapshot("c", items, Map.of("c:ingots/steel", List.of("b:steel_ingot"),
                "c:storage_blocks/steel", List.of("b:steel_block"),
                "c:storage_blocks/marble", List.of("b:marble_block"),
                "c:nuggets/chicken", List.of("b:chicken_nugget")));
        var findings = UntaggedLookalikeDetector.detect(snapshot).stream()
                .filter(finding -> finding.reason().startsWith("Item ID and form"))
                .map(UntaggedFinding::suggestedTag).collect(Collectors.toSet());
        assertEquals(Set.of("c:ingots/steel", "c:storage_blocks/steel"), findings);
        assertTrue(DuplicateNameDetector.detect(snapshot).isEmpty());
    }

    @Test
    void skipsAlreadyUnifiedForms() {
        var snapshot = snapshot("forge", List.of(item("a", "steel_ingot", false), item("b", "steel_ingot", false)),
                Map.of("forge:ingots/steel", List.of("a:steel_ingot", "b:steel_ingot")));
        assertTrue(DuplicateNameDetector.detect(snapshot).isEmpty());
        assertTrue(UntaggedLookalikeDetector.detect(snapshot).isEmpty());
    }

    private static ItemInfo item(String mod, String name, boolean block) {
        return new ItemInfo(mod + ":" + name, mod, name, false, 0, 0, block, List.of());
    }

    private static RegistrySnapshot snapshot(String namespace, List<ItemInfo> items, Map<String, List<String>> tags) {
        return new RegistrySnapshot("1.20.1", "forge", namespace, "", List.of(), items, tags, List.of());
    }
}
