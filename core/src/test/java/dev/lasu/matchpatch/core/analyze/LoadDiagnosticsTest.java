package dev.lasu.matchpatch.core.analyze;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class LoadDiagnosticsTest {
    @TempDir Path game;

    private Path log(String text) throws IOException {
        return Files.writeString(Files.createDirectories(game.resolve("logs")).resolve("latest.log"), text);
    }

    private Path crash(String suffix, String text) throws IOException {
        return Files.writeString(Files.createDirectories(game.resolve("crash-reports")).resolve("crash-" + suffix + ".txt"), text);
    }

    @Test void deduplicatesNewestFirstAndExposesOnlyIdentifiers() throws IOException {
        log("""
                [09:12:34] [Server thread/ERROR] [minecraft/RecipeManager]: Parsing error loading recipe food:smelting/rye
                [09:12:34] [Server thread/ERROR]: Couldn't load tag c:ingots/bronze as it is missing following references: private:other
                com.google.gson.JsonSyntaxException: Unknown item 'old:flour' from /home/bob/secret
                [09:12:35] [Server thread/ERROR]: Parsing error loading recipe food:smelting/rye
                [09:12:36] [Server thread/INFO]: Unknown item chat:player
                [09:12:36] [Server thread/ERROR]: <player> Unknown item chat:player
                Unknown item C:\\secret.txt
                Failed to load recipe https://example.com/secret
                Failed to load recipe file:../secret
                Unknown item foo:bar@example.com
                Unknown item server.example.com:25565
                Failed to load recipe localhost:25565
                """);
        var lines = LoadDiagnostics.inspect(game);
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).startsWith("Latest log · food:smelting/rye"));
        assertTrue(lines.get(1).contains("old:flour"));
        assertTrue(lines.get(2).contains("c:ingots/bronze"));
        assertFalse(lines.toString().matches(".*(private|secret|player|home|bob|example).*"));
    }

    @Test void recognizesBothLoaderFamiliesAndMostRecentCrashOnly() throws IOException {
        log("""
                [12Dec2026 10:34:12.123] [main/ERROR] [net.minecraftforge.fml.ModLoader/LOADING]: Mod addon requires library 1.2
                - Mod 'Fancy Mod' (fancy_mod) 1.3 requires any version of fabric-api, which is missing!
                [10:01:14] [main/ERROR]: Mixin apply for mod mymod failed SomeMixin in private.pack
                """);
        Files.setLastModifiedTime(crash("old", "Failure message: Hidden (old) has failed to load correctly"), FileTime.fromMillis(1));
        crash("new", """
                Failure message: Recipe Helper (recipehelper) has failed to load correctly
                Caused by: java.lang.NoSuchMethodError: private.pack.Data.parse()
                """);
        var lines = LoadDiagnostics.inspect(game);
        assertEquals(5, lines.size());
        assertTrue(lines.get(0).contains("mymod"));
        assertTrue(lines.get(1).contains("fancy_mod"));
        assertTrue(lines.get(2).contains("addon requires library"));
        assertTrue(lines.get(3).startsWith("Past crash · recipehelper"));
        assertTrue(lines.get(4).contains("Missing method"));
        assertFalse(lines.toString().matches(".*(private|old|Fancy Mod|Hidden).*"));
    }

    @Test void extractsOnlyDependencyIdsFromContinuationLines() throws IOException {
        log("""
                [09:12:34] [main/ERROR]: Missing or unsupported mandatory dependencies:
                    Mod ID: 'forge_lib', Requested by: 'gear_mod', Expected range: '[2.0,)', Actual version: '[MISSING]'
                    - Mod 'My Furniture' (myfurniture) 1.2 requires version 3 or later of mod 'Library' (lib-x), which is missing!
                """);
        var lines = LoadDiagnostics.inspect(game);
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).contains("myfurniture requires lib-x"));
        assertTrue(lines.get(1).contains("gear_mod requested forge_lib"));
    }

    @Test void boundsBothInputsAndKeepsRelevantEnds() throws IOException {
        String middle = "x".repeat(300_000);
        log("Unknown item old:ignored\n" + middle + "\n" + IntStream.range(0, 100)
                .mapToObj(i -> "Failed to load recipe a:recipe_" + i).collect(Collectors.joining("\n")));
        crash("big", "java.lang.NoClassDefFoundError: hidden\n" + middle + "\njava.lang.NoSuchFieldError: ignored");
        var lines = LoadDiagnostics.inspect(game);
        assertEquals(17, lines.size());
        assertTrue(lines.get(0).contains("a:recipe_99"));
        assertTrue(lines.get(16).startsWith("Past crash · Class unavailable"));
        assertFalse(lines.toString().contains("ignored"));
    }

    @Test void rejectsSymlinkFilesAndDirectories() throws IOException {
        assertTrue(LoadDiagnostics.inspect(game).isEmpty());
        Path actual = Files.createDirectory(game.resolve("actual"));
        Path source = Files.writeString(actual.resolve("latest.log"), "Unknown item secret:unrelated");
        Files.createSymbolicLink(game.resolve("logs"), actual);
        Files.createSymbolicLink(Files.createDirectory(game.resolve("crash-reports")).resolve("crash-a.txt"), source);
        assertTrue(LoadDiagnostics.inspect(game).isEmpty());
        Files.delete(game.resolve("logs"));
        Files.createSymbolicLink(Files.createDirectory(game.resolve("logs")).resolve("latest.log"), source);
        crash("safe", "java.lang.UnsupportedClassVersionError: hidden");
        var lines = LoadDiagnostics.inspect(game);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("Unsupported class version"));
    }
}
