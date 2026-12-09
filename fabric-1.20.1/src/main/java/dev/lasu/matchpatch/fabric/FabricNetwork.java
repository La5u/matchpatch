package dev.lasu.matchpatch.fabric;

import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class FabricNetwork {
    public static final ResourceLocation CHANNEL_ID = new ResourceLocation("matchpatch", "ui");
    public static final int OPEN = 0;
    public static final int RESULT = 1;
    public static final int ACTION = 2;
    public static final int MAX_CHUNKS = 256;
    public static final int TO_CLIENT_CHUNK = 256 * 1024;
    public static final int TO_SERVER_CHUNK = 30_000;
    static final int PERMISSION_LEVEL = 2;
    private static final long UPLOAD_TIMEOUT = TimeUnit.SECONDS.toNanos(30);
    private static final AtomicInteger TRANSFER_IDS = new AtomicInteger();
    // Accessed only from the server thread.
    private static final Map<ServerGamePacketListenerImpl, Upload> UPLOADS = new HashMap<>();

    public record Chunk(int transferId, int index, int total, byte[] data) {
        public static Chunk read(FriendlyByteBuf buffer, int maxBytes) {
            var chunk = new Chunk(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(),
                    buffer.readByteArray(maxBytes));
            if (buffer.isReadable()) {
                throw new IllegalArgumentException("Unexpected bytes after the transfer chunk");
            }
            return chunk;
        }
    }

    private static final class Upload {
        final ChunkAssembler chunks = new ChunkAssembler(MAX_CHUNKS, MAX_CHUNKS * TO_SERVER_CHUNK);
        long lastChunk;
    }

    private FabricNetwork() {}

    static boolean canOpen(ServerPlayer player) {
        return ServerPlayNetworking.canSend(player, CHANNEL_ID);
    }

    static void sendOpen(ServerPlayer player, byte[] payload) {
        sendToClient(player, OPEN, payload);
    }

    static void sendResult(ServerPlayer player, byte[] payload) {
        sendToClient(player, RESULT, payload);
    }

    static void sendFailure(ServerPlayer player, String message) {
        sendResult(player, PayloadCodec.encodeGzip(new ActionResponse(false, message, false, null)));
    }

    private static void sendToClient(ServerPlayer player, int type, byte[] payload) {
        if (canOpen(player)) {
            send(type, payload, TO_CLIENT_CHUNK, buffer -> ServerPlayNetworking.send(player, CHANNEL_ID, buffer));
        }
    }

    public static void send(int type, byte[] payload, int chunkBytes, Consumer<FriendlyByteBuf> sender) {
        if (payload.length > MAX_CHUNKS * chunkBytes) {
            throw new IllegalArgumentException("Too much data to send (" + payload.length / 1024 + " KiB)");
        }
        var chunks = PayloadCodec.splitChunks(payload, chunkBytes);
        int id = TRANSFER_IDS.incrementAndGet();
        for (int index = 0; index < chunks.size(); index++) {
            var buffer = PacketByteBufs.create();
            buffer.writeVarInt(type).writeVarInt(id).writeVarInt(index).writeVarInt(chunks.size())
                    .writeByteArray(chunks.get(index));
            sender.accept(buffer);
        }
    }

    static void receive(ServerGamePacketListenerImpl connection, Chunk chunk, FabricServerSession session) {
        var player = connection.player;
        if (!player.hasPermissions(PERMISSION_LEVEL)) {
            forget(connection);
            if (chunk.index() == chunk.total() - 1) {
                sendFailure(player, "Match & Patch needs permission level " + PERMISSION_LEVEL + ".");
            }
            return;
        }
        try {
            var upload = UPLOADS.computeIfAbsent(connection, ignored -> new Upload());
            upload.lastChunk = System.nanoTime();
            byte[] payload = upload.chunks.accept(chunk);
            if (payload != null) {
                forget(connection);
                session.handle(player, payload);
            }
        } catch (IllegalArgumentException e) {
            forget(connection);
            if (chunk.index() == chunk.total() - 1) {
                sendFailure(player, e.getMessage() + ".");
            }
        }
    }

    static void forget(ServerGamePacketListenerImpl connection) {
        UPLOADS.remove(connection);
    }

    static void expireUploads() {
        long now = System.nanoTime();
        UPLOADS.values().removeIf(upload -> now - upload.lastChunk >= UPLOAD_TIMEOUT);
    }

    static void clear() {
        UPLOADS.clear();
    }
}
