package dev.lasu.matchpatch.core.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

public final class JarIconExtractor implements Function<String, byte[]> {
    private static final Pattern RESOURCE_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final List<String> TEXTURES = List.of("layer0", "all", "particle", "planks", "front", "side");
    private static final int MAX_BYTES = 512 * 1024;
    private static final int CACHE_CAPACITY = 256;

    private final List<Function<String, Path>> modFiles;
    private final Class<?> resourceAnchor;
    private final ConcurrentHashMap<String, Optional<byte[]>> cache = new ConcurrentHashMap<>();

    public JarIconExtractor(List<Function<String, Path>> modFiles, Class<?> resourceAnchor) {
        this.modFiles = List.copyOf(modFiles);
        this.resourceAnchor = resourceAnchor;
    }

    static boolean isResourceId(String id) {
        return RESOURCE_ID.matcher(id).matches() && Arrays.stream(id.split("[:/]", -1))
                .noneMatch(part -> part.isEmpty() || part.equals(".") || part.equals(".."));
    }

    @Override
    public byte[] apply(String id) {
        if (!isResourceId(id)) return null;
        var cached = cache.get(id);
        if (cached != null) return cached.orElse(null);

        var icon = Optional.ofNullable(extract(id));
        synchronized (cache) {
            if (cache.size() >= CACHE_CAPACITY) cache.clear();
            return cache.computeIfAbsent(id, key -> icon).orElse(null);
        }
    }

    private byte[] extract(String id) {
        Map<String, String> textures = new LinkedHashMap<>();
        var parents = new HashSet<String>();
        JsonArray elements = null;
        String cubeTemplate = null;
        boolean flat = false;
        int colon = id.indexOf(':');
        String modelId = id.substring(0, colon + 1) + "item/" + id.substring(colon + 1);
        while (isResourceId(modelId) && parents.add(modelId)) {
            if (modelId.equals("minecraft:item/generated") || modelId.equals("minecraft:item/handheld")) {
                flat = true;
            }
            if (cubeTemplate == null && BlockIconRenderer.isCubeTemplate(modelId)) cubeTemplate = modelId;
            byte[] data = read(asset(modelId, "models/", ".json"));
            if (data == null) break;
            try {
                JsonElement model = JsonParser.parseString(new String(data, StandardCharsets.UTF_8));
                if (!model.isJsonObject()) break;
                var object = model.getAsJsonObject();
                JsonElement entries = object.get("textures");
                if (entries != null && entries.isJsonObject()) {
                    entries.getAsJsonObject().entrySet().forEach(entry ->
                            textures.putIfAbsent(entry.getKey(), string(entry.getValue())));
                }
                JsonElement geometry = object.get("elements");
                if (elements == null && geometry != null && geometry.isJsonArray()
                        && !geometry.getAsJsonArray().isEmpty()) {
                    elements = geometry.getAsJsonArray();
                }
                modelId = qualify(string(object.get("parent")));
            } catch (JsonParseException ignored) {
                break;
            }
        }

        if (!flat) {
            byte[] rendered = BlockIconRenderer.render(elements, cubeTemplate,
                    texture -> readTexture(texture, textures));
            if (rendered != null) return rendered;
        }

        var layers = new LinkedHashSet<>(TEXTURES);
        layers.addAll(textures.keySet());
        for (String layer : layers) {
            byte[] png = readTexture("#" + layer, textures);
            if (png != null) return png;
        }

        byte[] item = read(asset(id, "textures/item/", ".png"));
        return item != null ? item : read(asset(id, "textures/block/", ".png"));
    }

    private byte[] readTexture(String texture, Map<String, String> textures) {
        var aliases = new HashSet<String>();
        while (texture.startsWith("#") && aliases.add(texture)) {
            texture = textures.getOrDefault(texture.substring(1), "");
        }
        String id = qualify(texture);
        return isResourceId(id) ? read(asset(id, "textures/", ".png")) : null;
    }

    static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : "";
    }

    private static String qualify(String id) {
        return id.contains(":") ? id : "minecraft:" + id;
    }

    private static String asset(String id, String directory, String suffix) {
        int colon = id.indexOf(':');
        return "assets/" + id.substring(0, colon) + "/" + directory + id.substring(colon + 1) + suffix;
    }

    private byte[] read(String asset) {
        for (var modFile : modFiles) {
            Path path = modFile.apply(asset);
            if (path == null || !Files.isRegularFile(path)) continue;
            try (InputStream input = Files.newInputStream(path)) {
                byte[] bytes = readLimited(input);
                if (bytes != null) return bytes;
            } catch (IOException ignored) {
                // A missing or unreadable asset can still be available through another source.
            }
        }
        try (InputStream input = resourceAnchor.getResourceAsStream("/" + asset)) {
            return input == null ? null : readLimited(input);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static byte[] readLimited(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BYTES + 1);
        return bytes.length > 0 && bytes.length <= MAX_BYTES ? bytes : null;
    }
}
