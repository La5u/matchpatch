package dev.lasu.matchpatch.core.net;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

public final class PayloadCodec {
    /** Limits what a small compressed packet can expand to. */
    public static final int MAX_JSON_BYTES = 64 * 1024 * 1024;
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();

    private PayloadCodec() {}

    public static byte[] encodeGzip(Object obj) {
        byte[] json = JSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
        if (json.length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Payload exceeds " + MAX_JSON_BYTES + " bytes");
        }
        var output = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(output)) {
            gzip.write(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return output.toByteArray();
    }

    /** Throws IllegalArgumentException for any malformed or oversized payload. */
    public static <T> T decodeGzip(byte[] bytes, Class<T> type) {
        return decodeGzip(bytes, type, MAX_JSON_BYTES);
    }

    static <T> T decodeGzip(byte[] bytes, Class<T> type, int maxJsonBytes) {
        byte[] json;
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            json = gzip.readNBytes(maxJsonBytes + 1);
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid compressed payload", e);
        }
        if (json.length > maxJsonBytes) {
            throw new IllegalArgumentException("Payload exceeds " + maxJsonBytes + " bytes");
        }
        T value;
        try {
            value = JSON.fromJson(new String(json, StandardCharsets.UTF_8), type);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid payload JSON", e);
        }
        if (value == null) {
            throw new IllegalArgumentException("Empty payload");
        }
        return value;
    }

    public static List<byte[]> splitChunks(byte[] data, int maxChunkBytes) {
        if (maxChunkBytes <= 0) {
            throw new IllegalArgumentException("Chunk size must be positive");
        }
        var chunks = new ArrayList<byte[]>();
        for (int start = 0; start < data.length; ) {
            int end = start + Math.min(maxChunkBytes, data.length - start);
            chunks.add(Arrays.copyOfRange(data, start, end));
            start = end;
        }
        return List.copyOf(chunks);
    }

    /** Expects the chunks in their original order. */
    public static byte[] reassembleChunks(List<byte[]> chunks) {
        var output = new ByteArrayOutputStream();
        chunks.forEach(output::writeBytes);
        return output.toByteArray();
    }
}
