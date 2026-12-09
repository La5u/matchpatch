package dev.lasu.matchpatch.fabric;

import dev.lasu.matchpatch.core.net.PayloadCodec;

import java.util.ArrayList;
import java.util.List;

/** Collects one transfer at a time. Minecraft connections keep packets in order, so a gap means a bad sender. */
public final class ChunkAssembler {
    private final int maxChunks;
    private final int maxBytes;
    private final List<byte[]> chunks = new ArrayList<>();
    private int transferId;
    private int total;
    private int bytes;

    public ChunkAssembler(int maxChunks, int maxBytes) {
        this.maxChunks = maxChunks;
        this.maxBytes = maxBytes;
    }

    /** Returns the complete payload, or null while chunks are missing. */
    public synchronized byte[] accept(FabricNetwork.Chunk chunk) {
        if (chunk.index() == 0) {
            clear();
            transferId = chunk.transferId();
            total = chunk.total();
        }
        if (total < 1 || total > maxChunks || chunk.total() != total || chunk.transferId() != transferId
                || chunk.index() != chunks.size() || chunk.data().length > maxBytes - bytes) {
            clear();
            throw new IllegalArgumentException("The transfer is incomplete or too large");
        }
        chunks.add(chunk.data());
        bytes += chunk.data().length;
        if (chunks.size() < total) {
            return null;
        }
        byte[] result = PayloadCodec.reassembleChunks(chunks);
        clear();
        return result;
    }

    /** Drops a half-received transfer, e.g. when the connection closes. */
    public synchronized void clear() {
        chunks.clear();
        total = 0;
        bytes = 0;
    }
}
