package dev.lasu.matchpatch.fabric;

import dev.lasu.matchpatch.core.net.PayloadCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public record FabricChunkPayload(Type<FabricChunkPayload> type, int transferId, byte kind, int index, int total,
                                 byte[] data) implements CustomPacketPayload {
    static final Type<FabricChunkPayload> S2C = new Type<>(ResourceLocation.fromNamespaceAndPath("matchpatch", "s2c_chunk"));
    static final Type<FabricChunkPayload> C2S = new Type<>(ResourceLocation.fromNamespaceAndPath("matchpatch", "c2s_chunk"));
    static final byte OPEN = 0;
    static final byte RESPONSE = 1;
    static final byte REQUEST = 2;

    // Vanilla caps serverbound custom payloads at 32 KiB including our chunk header.
    private static final int C2S_CHUNK_BYTES = 30_000;
    private static final int S2C_CHUNK_BYTES = 512 * 1024;
    private static final int SERVER_MAX_BYTES = 8 * 1024 * 1024;
    private static final int CLIENT_MAX_BYTES = 65 * 1024 * 1024;
    private static final int SERVER_MAX_CHUNKS = 256;
    private static final int CLIENT_MAX_CHUNKS = 132;
    private static final AtomicInteger TRANSFER_IDS = new AtomicInteger();

    static final StreamCodec<RegistryFriendlyByteBuf, FabricChunkPayload> S2C_CODEC = codec(S2C, S2C_CHUNK_BYTES);
    static final StreamCodec<RegistryFriendlyByteBuf, FabricChunkPayload> C2S_CODEC = codec(C2S, C2S_CHUNK_BYTES);

    private static StreamCodec<RegistryFriendlyByteBuf, FabricChunkPayload> codec(
            Type<FabricChunkPayload> type, int maxChunkBytes) {
        return StreamCodec.of(FabricChunkPayload::write, buf -> new FabricChunkPayload(type,
                buf.readVarInt(), buf.readByte(), buf.readVarInt(), buf.readVarInt(), buf.readByteArray(maxChunkBytes)));
    }

    private static void write(RegistryFriendlyByteBuf buf, FabricChunkPayload chunk) {
        buf.writeVarInt(chunk.transferId());
        buf.writeByte(chunk.kind());
        buf.writeVarInt(chunk.index());
        buf.writeVarInt(chunk.total());
        buf.writeByteArray(chunk.data());
    }

    static List<FabricChunkPayload> encode(Type<FabricChunkPayload> type, byte kind, Object value) {
        boolean upload = type.equals(C2S);
        byte[] gzip = PayloadCodec.encodeGzip(value);
        int chunkBytes = upload ? C2S_CHUNK_BYTES : S2C_CHUNK_BYTES;
        int maxBytes = upload ? SERVER_MAX_BYTES : CLIENT_MAX_BYTES;
        int maxChunks = upload ? SERVER_MAX_CHUNKS : CLIENT_MAX_CHUNKS;
        if (gzip.length > Math.min(maxBytes, maxChunks * chunkBytes)) {
            throw new IllegalArgumentException("Match & Patch transfer exceeds the network limit.");
        }
        List<byte[]> parts = PayloadCodec.splitChunks(gzip, chunkBytes);
        List<FabricChunkPayload> chunks = new ArrayList<>(parts.size());
        int transferId = TRANSFER_IDS.incrementAndGet();
        for (int index = 0; index < parts.size(); index++) {
            chunks.add(new FabricChunkPayload(type, transferId, kind, index, parts.size(), parts.get(index)));
        }
        return chunks;
    }

    /** One active transfer per direction and connection, used only on the owning game thread. */
    static final class Assembler {
        private final int maxBytes;
        private final int maxChunks;
        private final List<byte[]> parts = new ArrayList<>();
        private int transferId;
        private byte kind;
        private int total;
        private int bytes;

        Assembler(Type<FabricChunkPayload> type) {
            boolean upload = type.equals(C2S);
            maxBytes = upload ? SERVER_MAX_BYTES : CLIENT_MAX_BYTES;
            maxChunks = upload ? SERVER_MAX_CHUNKS : CLIENT_MAX_CHUNKS;
        }

        byte[] accept(FabricChunkPayload chunk) {
            if (chunk.index() == 0) {
                reset();
                if (chunk.total() <= 0 || chunk.total() > maxChunks) {
                    throw new IllegalArgumentException("Invalid chunk count.");
                }
                transferId = chunk.transferId();
                kind = chunk.kind();
                total = chunk.total();
            } else if (parts.isEmpty() || chunk.transferId() != transferId || chunk.index() != parts.size()
                    || chunk.total() != total || chunk.kind() != kind) {
                reset();
                throw new IllegalArgumentException("Out-of-order chunk.");
            }
            bytes += chunk.data().length;
            if (bytes > maxBytes) {
                reset();
                throw new IllegalArgumentException("Transfer exceeds the network limit.");
            }
            parts.add(chunk.data());
            if (parts.size() < total) {
                return null;
            }
            byte[] gzip = PayloadCodec.reassembleChunks(parts);
            reset();
            return gzip;
        }

        void reset() {
            bytes = 0;
            parts.clear();
        }
    }
}
