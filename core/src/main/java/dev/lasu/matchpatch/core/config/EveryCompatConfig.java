package dev.lasu.matchpatch.core.config;

import dev.lasu.matchpatch.core.export.DatapackExporter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Edits Every Compat toggles line by line so that everything else in the file stays as it was. */
public final class EveryCompatConfig {
    public static final String FILE_NAME = "everycomp-entries.toml";
    private static final List<String> WOOD_TYPES = List.of("types", "wood_type");
    private static final List<String> ENTRIES = List.of("entries", "wood_type");
    private static final List<String> LEGACY_ENTRIES = List.of("entries");
    private static final Pattern BOOLEAN = Pattern.compile("\\s*(true|false)\\s*(?:#.*)?", Pattern.DOTALL);
    private static final Pattern BARE_KEY = Pattern.compile("[A-Za-z0-9_-]+");

    private EveryCompatConfig() {}

    public static EveryCompatState read(Path configDir, boolean installed) throws IOException {
        Path file = configDir.resolve(FILE_NAME);
        if (!Files.exists(file)) {
            return new EveryCompatState(installed, false, Map.of(), Map.of());
        }
        var woodTypes = new LinkedHashMap<String, Map<String, Boolean>>();
        var entries = new LinkedHashMap<String, Map<String, Boolean>>();
        var legacy = new LinkedHashMap<String, Map<String, Boolean>>();
        for (Toggle toggle : Document.parse(Files.readString(file)).toggles.values()) {
            collect(toggle, WOOD_TYPES, woodTypes);
            collect(toggle, ENTRIES, entries);
            collect(toggle, LEGACY_ENTRIES, legacy);
        }
        legacy.remove("wood_type");
        legacy.forEach((mod, toggles) -> toggles.forEach((name, enabled) ->
                entries.computeIfAbsent(mod, key -> new LinkedHashMap<>()).putIfAbsent(name, enabled)));
        return new EveryCompatState(installed, true, woodTypes, entries);
    }

    public static void applyEdits(Path configDir, EveryCompatEdits edits) throws IOException {
        if (edits == null || edits.isEmpty()) {
            return;
        }
        Path file = configDir.resolve(FILE_NAME);
        boolean exists = Files.exists(file);
        String before = exists ? Files.readString(file) : "";
        Document document = Document.parse(before);
        edits.woodTypeToggles().forEach((mod, toggles) -> toggles.forEach((name, enabled) ->
                document.set(List.of(path(WOOD_TYPES, mod)), name, enabled)));
        edits.entryToggles().forEach((mod, toggles) -> toggles.forEach((name, enabled) ->
                document.set(List.of(path(ENTRIES, mod), path(LEGACY_ENTRIES, mod)), name, enabled)));
        String after = document.render();
        if (!exists || !after.equals(before)) {
            DatapackExporter.writeToDirectory(configDir, Map.of(FILE_NAME, after));
        }
    }

    private static void collect(Toggle toggle, List<String> root, Map<String, Map<String, Boolean>> output) {
        List<String> path = toggle.path();
        if (path.size() == root.size() + 2 && path.subList(0, root.size()).equals(root)) {
            output.computeIfAbsent(path.get(root.size()), key -> new LinkedHashMap<>())
                    .put(path.get(root.size() + 1), toggle.value());
        }
    }

    private static List<String> path(List<String> parent, String... children) {
        var result = new ArrayList<>(parent);
        result.addAll(List.of(children));
        return List.copyOf(result);
    }

    private record Toggle(List<String> path, int sectionDepth, int line, int start, int end, boolean value) {}

    private record Section(String indent, int lastLine) {}

    private record Key(List<String> parts, int end) {}

    private static final class Document {
        private final List<String> lines = new ArrayList<>();
        private final String newline;
        private final Map<List<String>, Toggle> toggles = new LinkedHashMap<>();
        private final Map<List<String>, Toggle> lastSibling = new HashMap<>();
        private final Map<List<String>, Section> sections = new HashMap<>();
        private final Map<Integer, List<String>> insertions = new HashMap<>();
        private final Map<List<String>, List<String>> newSections = new LinkedHashMap<>();
        // Open multiline value, carried from one line to the next.
        private String openString;
        private int depth;

        private Document(String text) {
            newline = text.contains("\r\n") ? "\r\n" : "\n";
            for (int start = 0; start < text.length(); ) {
                int end = text.indexOf('\n', start);
                end = end < 0 ? text.length() : end + 1;
                lines.add(text.substring(start, end));
                start = end;
            }
        }

        static Document parse(String text) throws IOException {
            var document = new Document(text);
            document.parse();
            return document;
        }

        private void parse() throws IOException {
            List<String> section = List.of();
            for (int index = 0; index < lines.size(); index++) {
                String line = lines.get(index);
                if (openString != null || depth > 0) {
                    scanValue(line, 0);
                    touch(section, index);
                    continue;
                }
                int start = skipSpace(line, 0);
                if (start == line.length() || line.charAt(start) == '#') {
                    continue;
                }
                boolean header = line.charAt(start) == '[';
                boolean array = line.startsWith("[[", start);
                Key key = key(line, header ? start + (array ? 2 : 1) : start);
                if (key == null || !line.startsWith(header ? array ? "]]" : "]" : "=", key.end())) {
                    throw new IOException("Invalid TOML in " + FILE_NAME + " on line " + (index + 1));
                }
                if (header) {
                    // Array tables have no unique path, so their contents are never edited.
                    section = array ? null : key.parts();
                    if (!array) {
                        sections.put(section, new Section(line.substring(0, start), index));
                    }
                    continue;
                }
                touch(section, index);
                Matcher value = BOOLEAN.matcher(line).region(key.end() + 1, line.length());
                if (!value.matches()) {
                    scanValue(line, key.end() + 1);
                } else if (section != null) {
                    List<String> path = path(section, key.parts().toArray(String[]::new));
                    var toggle = new Toggle(path, section.size(), index, value.start(1), value.end(1),
                            value.group(1).equals("true"));
                    toggles.put(path, toggle);
                    lastSibling.put(path.subList(0, path.size() - 1), toggle);
                }
            }
            if (openString != null || depth > 0) {
                throw new IOException("Unterminated value in " + FILE_NAME);
            }
        }

        private void touch(List<String> section, int line) {
            if (section != null) {
                sections.computeIfPresent(section, (key, old) -> new Section(old.indent(), line));
            }
        }

        /** Parents are alternative locations, with the preferred one first. */
        void set(List<List<String>> parents, String name, boolean enabled) {
            boolean found = false;
            for (List<String> parent : parents) {
                Toggle toggle = toggles.get(path(parent, name));
                if (toggle != null) {
                    String line = lines.get(toggle.line());
                    lines.set(toggle.line(), line.substring(0, toggle.start()) + enabled + line.substring(toggle.end()));
                    found = true;
                }
            }
            if (found) {
                return;
            }
            for (List<String> parent : parents) {
                Toggle sibling = lastSibling.get(parent);
                Section section = sections.get(parent);
                if (sibling != null) {
                    // A table made of dotted keys cannot be reopened with a header, so reuse the sibling's prefix.
                    String line = lines.get(sibling.line());
                    List<String> relative = path(parent, name).subList(sibling.sectionDepth(), parent.size() + 1);
                    insert(sibling.line(), line.substring(0, skipSpace(line, 0)) + format(relative) + " = " + enabled);
                    return;
                }
                if (section != null) {
                    insert(section.lastLine(), section.indent() + format(List.of(name)) + " = " + enabled);
                    return;
                }
            }
            newSections.computeIfAbsent(parents.get(0), key -> new ArrayList<>())
                    .add(format(List.of(name)) + " = " + enabled);
        }

        private void insert(int after, String line) {
            insertions.computeIfAbsent(after, key -> new ArrayList<>()).add(line);
        }

        String render() {
            var output = new StringBuilder();
            for (int index = 0; index < lines.size(); index++) {
                output.append(lines.get(index));
                for (String added : insertions.getOrDefault(index, List.of())) {
                    endLine(output);
                    output.append(added).append(newline);
                }
            }
            newSections.forEach((path, added) -> {
                if (!output.isEmpty()) {
                    endLine(output);
                    output.append(newline);
                }
                output.append('[').append(format(path)).append(']').append(newline);
                added.forEach(line -> output.append(line).append(newline));
            });
            return output.toString();
        }

        private void endLine(StringBuilder output) {
            if (output.charAt(output.length() - 1) != '\n') {
                output.append(newline);
            }
        }

        private void scanValue(String line, int index) {
            while (index < line.length()) {
                if (openString != null) {
                    int end = stringEnd(line, index, openString);
                    if (end < 0) {
                        // Only triple-quoted strings can continue on the next line.
                        if (openString.length() == 1) openString = null;
                        return;
                    }
                    openString = null;
                    index = end;
                    continue;
                }
                char c = line.charAt(index);
                if (c == '#') {
                    return;
                }
                if (c == '"' || c == '\'') {
                    String triple = String.valueOf(c).repeat(3);
                    openString = line.startsWith(triple, index) ? triple : String.valueOf(c);
                    index += openString.length();
                    continue;
                }
                if (c == '[' || c == '{') depth++;
                if (c == ']' || c == '}') depth--;
                index++;
            }
        }
    }

    /** Returns the index after the closing delimiter, or -1. */
    private static int stringEnd(String line, int index, String delimiter) {
        for (; index < line.length(); index++) {
            if (delimiter.charAt(0) == '"' && line.charAt(index) == '\\') {
                index++;
            } else if (line.startsWith(delimiter, index)) {
                index += delimiter.length();
                // A multiline string may end with up to two extra quotes.
                while (delimiter.length() == 3 && index < line.length() && line.charAt(index) == delimiter.charAt(0)) {
                    index++;
                }
                return index;
            }
        }
        return -1;
    }

    private static Key key(String line, int index) {
        var parts = new ArrayList<String>();
        while (true) {
            index = skipSpace(line, index);
            if (index == line.length()) {
                return null;
            }
            char c = line.charAt(index);
            int end;
            if (c == '"' || c == '\'') {
                end = stringEnd(line, index + 1, String.valueOf(c));
                if (end < 0) {
                    return null;
                }
                String part = line.substring(index + 1, end - 1);
                part = c == '"' ? unescape(part) : part;
                if (part == null) {
                    return null;
                }
                parts.add(part);
            } else {
                Matcher bare = BARE_KEY.matcher(line).region(index, line.length());
                if (!bare.lookingAt()) {
                    return null;
                }
                parts.add(bare.group());
                end = bare.end();
            }
            index = skipSpace(line, end);
            if (index == line.length() || line.charAt(index) != '.') {
                return new Key(List.copyOf(parts), index);
            }
            index++;
        }
    }

    private static int skipSpace(String line, int index) {
        while (index < line.length() && Character.isWhitespace(line.charAt(index))) {
            index++;
        }
        return index;
    }

    private static String unescape(String value) {
        var output = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\\') {
                output.append(c);
                continue;
            }
            c = value.charAt(++i);
            switch (c) {
                case 'b' -> output.append('\b');
                case 't' -> output.append('\t');
                case 'n' -> output.append('\n');
                case 'f' -> output.append('\f');
                case 'r' -> output.append('\r');
                case '"', '\\' -> output.append(c);
                case 'u', 'U' -> {
                    int end = i + 1 + (c == 'u' ? 4 : 8);
                    try {
                        output.appendCodePoint(Integer.parseInt(value.substring(i + 1, end), 16));
                    } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
                        return null;
                    }
                    i = end - 1;
                }
                default -> {
                    return null;
                }
            }
        }
        return output.toString();
    }

    private static String format(List<String> path) {
        return String.join(".", path.stream().map(EveryCompatConfig::quote).toList());
    }

    private static String quote(String key) {
        if (BARE_KEY.matcher(key).matches()) {
            return key;
        }
        var output = new StringBuilder("\"");
        for (char c : key.toCharArray()) {
            if (c == '"' || c == '\\') {
                output.append('\\').append(c);
            } else if (c < 0x20 || c == 0x7f) {
                output.append(String.format("\\u%04x", (int) c));
            } else {
                output.append(c);
            }
        }
        return output.append('"').toString();
    }
}
