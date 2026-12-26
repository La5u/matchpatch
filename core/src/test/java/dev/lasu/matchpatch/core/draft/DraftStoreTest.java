package dev.lasu.matchpatch.core.draft;

import dev.lasu.matchpatch.core.config.AlmostUnifiedEdits;
import dev.lasu.matchpatch.core.config.EveryCompatEdits;
import dev.lasu.matchpatch.core.export.PatchPlan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class DraftStoreTest {
    @TempDir Path dir;

    @Test
    void savesReplacesAndClearsTheDraft() throws Exception {
        Path state = dir.resolve("new/.matchpatch");
        assertEquals(Optional.empty(), DraftStore.loadDraft(state));
        DraftStore.clearDraft(state);
        DraftStore.saveDraft(state, draft("datapack"));
        DraftStore.saveDraft(state, draft("kubejs"));
        assertEquals(Optional.of(draft("kubejs")), DraftStore.loadDraft(state));
        try (var files = Files.list(state)) {
            assertEquals(List.of(state.resolve("draft.json")), files.toList());
        }
        DraftStore.clearDraft(state);
        assertEquals(Optional.empty(), DraftStore.loadDraft(state));
    }

    @Test
    void fillsMissingFieldsAndKeepsUnchangedEditsNull() throws Exception {
        Files.writeString(dir.resolve("draft.json"), "{\"almostUnifiedEdits\":{\"ignoredTags\":[]}}");
        var draft = DraftStore.loadDraft(dir).orElseThrow();
        assertNull(draft.plan());
        assertEquals("datapack", draft.format());
        assertTrue(draft.everyCompatEdits().isEmpty());
        assertEquals(new AlmostUnifiedEdits(null, List.of()), draft.almostUnifiedEdits());
    }

    @Test
    void reportsCorruptFilesAsIoErrors() throws Exception {
        for (String broken : List.of("", "null", "[]", "{\"plan\":", "{\"format\":\"zip\"}")) {
            Path file = Files.writeString(dir.resolve("draft.json"), broken);
            assertThrows(IOException.class, () -> DraftStore.loadDraft(dir), broken);
            assertThrows(IOException.class, () -> DraftStore.importProject(file), broken);
        }
        assertThrows(IllegalArgumentException.class, () -> draft("zip"));
    }

    @Test
    void exportsAndImportsProjectsInsideTheProjectsDirectory() throws Exception {
        Path projects = dir.resolve("projects");
        Path file = DraftStore.exportProject(projects, "../../My Pack_1-a!", draft("kubejs"));
        assertEquals(projects.resolve("MyPack_1-a.matchpatch.json"), file);
        assertEquals(draft("kubejs"), DraftStore.importProject(file));
        for (String name : new String[]{null, "", "../..", "éß"}) {
            assertThrows(IllegalArgumentException.class, () -> DraftStore.exportProject(projects, name, draft("kubejs")));
        }
    }

    @Test
    void exportNeverReplacesAnotherProject() throws Exception {
        Path projects = dir.resolve("projects");
        Path first = DraftStore.exportProject(projects, "pack", draft("kubejs"));
        assertEquals(first, DraftStore.exportProject(projects, "pack", draft("kubejs")));
        Path second = DraftStore.exportProject(projects, "pa ck", draft("datapack"));
        assertEquals(projects.resolve("pack-2.matchpatch.json"), second);
        assertEquals(draft("kubejs"), DraftStore.importProject(first));
        assertEquals(draft("datapack"), DraftStore.importProject(second));
        Files.writeString(first, "broken");
        assertEquals(second, DraftStore.exportProject(projects, "pack", draft("datapack")));
        assertEquals("broken", Files.readString(first));
    }

    @Test
    void neverChangesADraftThroughALinkedStateFolder() throws Exception {
        Path other = dir.resolve("other/.matchpatch");
        DraftStore.saveDraft(other, draft("kubejs"));
        Path linked = Files.createDirectories(dir.resolve("world")).resolve(".matchpatch");
        Files.createSymbolicLink(linked, other);
        assertThrows(IOException.class, () -> DraftStore.saveDraft(linked, draft("datapack")));
        assertThrows(IOException.class, () -> DraftStore.clearDraft(linked));
        assertEquals(Optional.of(draft("kubejs")), DraftStore.loadDraft(other));
    }

    @Test
    void listsOnlyProjectsThatCanBeImportedByName() throws Exception {
        Path projects = dir.resolve("projects");
        assertEquals(List.of(), DraftStore.listProjects(projects));
        DraftStore.exportProject(projects, "zeta", draft("datapack"));
        DraftStore.exportProject(projects, "alpha", draft("datapack"));
        Files.writeString(projects.resolve("notes.json"), "{}");
        Files.writeString(projects.resolve("with space.matchpatch.json"), "{}");
        Files.writeString(projects.resolve(".matchpatch.json"), "{}");
        Files.createDirectory(projects.resolve("folder.matchpatch.json"));
        assertEquals(List.of("alpha", "zeta"), DraftStore.listProjects(projects));
    }

    private static DraftState draft(String format) {
        var plan = new PatchPlan("1.20.1", "forge", "Test",
                List.of(new PatchPlan.TagAddition("forge:fish", List.of("minecraft:cod"))),
                List.of(new PatchPlan.RecipeRewrite("example:stew", "minecraft:cod", "forge:fish", 2)),
                List.of(new PatchPlan.CustomConversion("example:a", "minecraft:cod", "minecraft:salmon", 1)),
                List.of("example:old"));
        return new DraftState(plan, new EveryCompatEdits(Map.of("mod", Map.of("fir", false)), Map.of()),
                new AlmostUnifiedEdits(List.of("minecraft"), null), format, 1234567890123L);
    }
}
