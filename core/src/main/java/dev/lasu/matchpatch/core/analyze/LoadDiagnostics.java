package dev.lasu.matchpatch.core.analyze;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Local, best-effort clues. Only controlled text and narrowly parsed identifiers may leave the server. */
public final class LoadDiagnostics {
    private static final int WINDOW = 256 * 1024;
    private static final int MAX_LINE = 4096;
    private static final int MAX_CLUES = 16;
    private static final int MAX_FILES = 512;

    // Restrict timestamped entries to warnings and errors. Also recognize specific loader continuation lines.
    private static final Pattern HEADER = Pattern.compile(
            "^\\[[^\\]]{1,64}] \\[[^\\]]{1,128}/(?:WARN|ERROR|FATAL)](?: \\[[^\\]]{1,180}])?:\\s*");
    private static final String MOD = "([a-z][a-z0-9_-]{0,62}+)";
    private static final String RESOURCE = "['\"#]*+([a-z][a-z0-9_-]{0,62}+:[a-z0-9_-][a-z0-9_./-]{0,95}+)"
            + "(?=$|\\s|['\",)]|:(?:\\s|$))";
    private static final Pattern RECIPE = Pattern.compile(
            "(?:Parsing error loading recipe|Failed to (?:parse|load) recipe|Error loading recipe) " + RESOURCE);
    private static final Pattern TAG = Pattern.compile(
            "(?:Couldn't load tag|Failed to load tag|Couldn't read tag list|Error loading tag) " + RESOURCE);
    private static final Pattern UNKNOWN = Pattern.compile("Unknown (item|tag)(?: id)?[: ]++" + RESOURCE);
    private static final Pattern DATA = Pattern.compile("(?:Couldn't parse data file|Failed to parse) " + RESOURCE);
    private static final Pattern DEPENDENCY = Pattern.compile("Mod " + MOD + " requires " + MOD + "(?=\\s|$)");
    private static final Pattern MISSING = Pattern.compile(
            "Mod ID: '" + MOD + "', Requested by: '" + MOD + "', Expected range:");
    private static final Pattern FABRIC = Pattern.compile("Mod '[^']{1,128}' \\(" + MOD + "\\) \\S+ requires ");
    private static final Pattern FABRIC_TARGET = Pattern.compile(" of mod '[^']{1,128}' \\(" + MOD + "\\),");
    private static final Pattern MIXIN = Pattern.compile("Mixin apply for mod " + MOD + " failed\\b");
    private static final Pattern FAILED = Pattern.compile("[^()]{1,128}\\(" + MOD + "\\) has failed to load correctly\\b");
    private static final Pattern EXCEPTION = Pattern.compile(
            "^(?:com\\.google\\.gson\\.Json(?:Syntax|Parse)Exception|java\\.lang\\.IllegalArgumentException): ");
    private static final Pattern COLOR = Pattern.compile("§[0-9a-fk-or]");

    private LoadDiagnostics() {}

    /** Use on the session worker. Each input is independent, so a missing crash report cannot hide log errors. */
    public static List<String> inspect(Path gameDir) {
        var result = new ArrayList<String>();
        Path root = gameDir.toAbsolutePath().normalize();
        for (Path dir = root; dir != null; dir = dir.getParent()) {
            if (Files.isSymbolicLink(dir)) return List.of();
        }
        try {
            Path logs = root.resolve("logs");
            if (Files.isDirectory(logs, LinkOption.NOFOLLOW_LINKS)) {
                read(logs.resolve("latest.log"), false, result);
            }
        } catch (IOException | SecurityException ignored) {
            // Logs can rotate during a scan. Don't copy exception text or paths to the client.
        }
        try {
            Path dir = root.resolve("crash-reports");
            if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                Path newest = newestCrash(dir);
                if (newest != null) read(newest, true, result);
            }
        } catch (IOException | DirectoryIteratorException | SecurityException ignored) {
            // Optional evidence only.
        }
        return List.copyOf(result);
    }

    private static Path newestCrash(Path dir) throws IOException {
        Path newest = null;
        long modified = Long.MIN_VALUE;
        int checked = 0;
        try (var files = Files.newDirectoryStream(dir)) {
            for (Path file : files) {
                if (++checked > MAX_FILES) return null; // Can't claim a partial listing is the newest.
                String name = file.getFileName().toString();
                if (!name.startsWith("crash-") || !name.endsWith(".txt")) continue;
                var meta = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!meta.isRegularFile()) continue;
                long stamp = meta.lastModifiedTime().toMillis();
                if (newest == null || stamp > modified || (stamp == modified && file.compareTo(newest) > 0)) {
                    newest = file;
                    modified = stamp;
                }
            }
        }
        return newest;
    }

    private static void read(Path file, boolean crash, List<String> out) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
        try (var channel = Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long length = channel.size();
            int size = (int) Math.min(WINDOW, length);
            long start = crash ? 0 : length - size;
            channel.position(start);
            ByteBuffer bytes = ByteBuffer.allocate(size);
            while (bytes.hasRemaining() && channel.read(bytes) > 0) { /* bounded to one window */ }
            String text = StandardCharsets.UTF_8.decode(bytes.flip()).toString();
            // Discard partial lines at window edges. Prefer recent reload errors and early crash causes.
            int first = start == 0 ? 0 : text.indexOf('\n') + 1;
            int last = start + size == length ? text.length() : text.lastIndexOf('\n');
            if (last <= first || (start > 0 && first == 0)) return;
            var clues = new LinkedHashSet<String>();
            String[] lines = text.substring(first, last).split("\n");
            for (int i = 0; i < lines.length && clues.size() < MAX_CLUES; i++) {
                String line = lines[crash ? i : lines.length - 1 - i];
                if (line.isBlank() || line.length() > MAX_LINE) continue;
                String clue = classify(line.strip(), crash);
                if (clue != null) clues.add(clue);
            }
            String prefix = crash ? "Past crash · " : "Latest log · ";
            for (String clue : clues) out.add(prefix + clue);
        }
    }

    private static String classify(String line, boolean crash) {
        if (line.startsWith("[")) {
            var header = HEADER.matcher(line);
            if (!header.find()) return null;
            line = line.substring(header.end());
        }
        line = COLOR.matcher(line).replaceAll("");
        if (line.startsWith("Failure message: ")) line = line.substring("Failure message: ".length()).stripLeading();
        if (line.startsWith("- Mod '")) line = line.substring(2);
        if (line.startsWith("Caused by: ")) line = line.substring("Caused by: ".length());
        if (line.startsWith("java.lang.UnsupportedClassVersionError:"))
            return "Unsupported class version. Compare the Java runtime with the mod requirements.";
        if (line.startsWith("java.lang.NoSuchMethodError:") || line.startsWith("java.lang.NoSuchFieldError:"))
            return "Missing method or field. Check mod and loader versions against each other.";
        if (line.startsWith("java.lang.NoClassDefFoundError:"))
            return "Class unavailable. Check dependencies and client/server compatibility.";
        line = EXCEPTION.matcher(line).replaceFirst("");
        var recipe = RECIPE.matcher(line);
        if (recipe.lookingAt()) return resource(recipe.group(1), "Recipe failed to load. Check its JSON and inputs.");
        var tag = TAG.matcher(line);
        if (tag.lookingAt()) return resource(tag.group(1), "Tag failed to load. Inspect its required members.");
        var unknown = UNKNOWN.matcher(line);
        if (unknown.lookingAt()) return resource(unknown.group(2), "Unknown " + unknown.group(1) + ". Check registry names.");
        var data = DATA.matcher(line);
        if (data.lookingAt()) return resource(data.group(1), "Data parsing failed. Check pack format and syntax.");
        var dep = DEPENDENCY.matcher(line);
        if (dep.lookingAt()) return dep.group(1) + " requires " + dep.group(2) + ". Check installation and version.";
        var missing = MISSING.matcher(line);
        if (missing.lookingAt()) return missing.group(2) + " requested " + missing.group(1) + ". Check dependency versions.";
        var fabric = FABRIC.matcher(line);
        if (fabric.lookingAt()) {
            var target = FABRIC_TARGET.matcher(line);
            if (target.find(fabric.end())) return fabric.group(1) + " requires " + target.group(1) + ". Check versions.";
            return fabric.group(1) + " reports a dependency requirement. Check versions.";
        }
        var mixin = MIXIN.matcher(line);
        if (mixin.lookingAt()) return "Mixin failed for " + mixin.group(1) + ". Check compatible mod versions.";
        if (crash) {
            var failed = FAILED.matcher(line);
            if (failed.lookingAt()) return failed.group(1) + " failed to load. Review the crash cause locally.";
        }
        return null;
    }

    private static String resource(String id, String guidance) {
        // Skip ambiguous host:port strings as well as URI and directory forms.
        if (id.contains("..") || id.contains("//") || id.endsWith("/")) return null;
        if (id.chars().skip(id.indexOf(':') + 1L).allMatch(Character::isDigit)) return null;
        return id + " · " + guidance;
    }
}
