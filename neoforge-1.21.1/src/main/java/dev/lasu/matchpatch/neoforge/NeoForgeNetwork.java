package dev.lasu.matchpatch.neoforge;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Chunked gzip transport. Registered as optional so vanilla clients can still join. */
public final class NeoForgeNetwork {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final byte KIND_OPEN = 0;
    public static final byte KIND_RESPONSE = 1;
    public static final byte KIND_REQUEST = 2;
    /** Serverbound custom payloads are capped at 32 KiB by vanilla. */
    public static final int C2S_CHUNK_BYTES = 30_000;
    public static final int S2C_CHUNK_BYTES = 512 * 1024;
    public static final int SERVER_MAX_BYTES = 8 * 1024 * 1024;
    public static final int SERVER_MAX_CHUNKS = 256;
    public static final int CLIENT_MAX_BYTES = 64 * 1024 * 1024;
    public static final int CLIENT_MAX_CHUNKS = 4096;

    private static final AtomicInteger TRANSFER_IDS = new AtomicInteger();
    private static final Map<UUID, ChunkAssembler> SERVER_ASSEMBLERS = new ConcurrentHashMap<>();

    private NeoForgeNetwork() {}

    public record Chunk(int transferId, byte kind, int index, int total, byte[] data) {
        static final StreamCodec<ByteBuf, Chunk> S2C_CODEC = StreamCodec.of(Chunk::write, raw -> read(raw, S2C_CHUNK_BYTES));
        static final StreamCodec<ByteBuf, Chunk> C2S_CODEC = StreamCodec.of(Chunk::write, raw -> read(raw, C2S_CHUNK_BYTES));

        private static void write(ByteBuf raw, Chunk chunk) {
            var buf = new FriendlyByteBuf(raw);
            buf.writeVarInt(chunk.transferId);
            buf.writeByte(chunk.kind);
            buf.writeVarInt(chunk.index);
            buf.writeVarInt(chunk.total);
            buf.writeByteArray(chunk.data);
        }

        private static Chunk read(ByteBuf raw, int maxBytes) {
            var buf = new FriendlyByteBuf(raw);
            return new Chunk(buf.readVarInt(), buf.readByte(), buf.readVarInt(), buf.readVarInt(),
                    buf.readByteArray(maxBytes));
        }
    }

    public record S2CChunk(Chunk chunk) implements CustomPacketPayload {
        public static final Type<S2CChunk> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("matchpatch", "s2c_chunk"));
        static final StreamCodec<ByteBuf, S2CChunk> CODEC = Chunk.S2C_CODEC.map(S2CChunk::new, S2CChunk::chunk);

        @Override
        public Type<S2CChunk> type() {
            return TYPE;
        }
    }

    public record C2SChunk(Chunk chunk) implements CustomPacketPayload {
        public static final Type<C2SChunk> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("matchpatch", "c2s_chunk"));
        static final StreamCodec<ByteBuf, C2SChunk> CODEC = Chunk.C2S_CODEC.map(C2SChunk::new, C2SChunk::chunk);

        @Override
        public Type<C2SChunk> type() {
            return TYPE;
        }
    }

    /** Reassembles one transfer at a time and rejects anything out of order or over its limits. */
    public static final class ChunkAssembler {
        private final int maxBytes;
        private final int maxChunks;
        private int transferId = -1;
        private byte kind;
        private int total;
        private int bytes;
        private java.util.ArrayList<byte[]> parts = new java.util.ArrayList<>();

        public ChunkAssembler(int maxBytes, int maxChunks) {
            this.maxBytes = maxBytes;
            this.maxChunks = maxChunks;
        }

        /** Returns the complete gzip bytes once the last chunk arrives, else null. */
        public synchronized byte[] accept(Chunk chunk) {
            if (chunk.index() == 0) {
                if (chunk.total() <= 0 || chunk.total() > maxChunks) {
                    reset();
                    throw new IllegalArgumentException("Transfer declares " + chunk.total() + " chunks (max " + maxChunks + ")");
                }
                reset();
                transferId = chunk.transferId();
                kind = chunk.kind();
                total = chunk.total();
            } else if (chunk.transferId() != transferId || chunk.index() != parts.size()
                    || chunk.total() != total || chunk.kind() != kind) {
                reset();
                throw new IllegalArgumentException("Out-of-order chunk");
            }
            bytes += chunk.data().length;
            if (bytes > maxBytes) {
                reset();
                throw new IllegalArgumentException("Transfer exceeds " + maxBytes + " bytes");
            }
            parts.add(chunk.data());
            if (parts.size() < total) {
                return null;
            }
            byte[] result = PayloadCodec.reassembleChunks(parts);
            reset();
            return result;
        }

        public synchronized byte kind() {
            return kind;
        }

        private void reset() {
            transferId = -1;
            total = 0;
            bytes = 0;
            parts = new java.util.ArrayList<>();
        }
    }

    public static void register(IEventBus modBus) {
        modBus.addListener(NeoForgeNetwork::onRegister);
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent event) ->
                SERVER_ASSEMBLERS.remove(event.getEntity().getUUID()));
    }

    private static void onRegister(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1").optional();
        registrar.playToClient(S2CChunk.TYPE, S2CChunk.CODEC, NeoForgeNetwork::handleS2C);
        registrar.playToServer(C2SChunk.TYPE, C2SChunk.CODEC, NeoForgeNetwork::handleC2S);
    }

    private static void handleS2C(S2CChunk payload, IPayloadContext context) {
        if (FMLEnvironment.dist.isClient()) {
            // Only the client dist ever resolves this class.
            dev.lasu.matchpatch.neoforge.client.ClientPacketHandler.onChunk(payload.chunk(), context);
        }
    }

    private static void handleC2S(C2SChunk payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        if (!player.hasPermissions(2)) {
            SERVER_ASSEMBLERS.remove(player.getUUID());
            LOGGER.warn("Rejected Match & Patch packet from {} without permission level 2", player.getGameProfile().getName());
            // The client waits for one answer per request, so reply once on the last chunk.
            if (payload.chunk().index() == payload.chunk().total() - 1) {
                sendResponse(player.server, player, new UiSyncPayload.ActionResponse(false,
                        "Match & Patch needs permission level 2.", false, null));
            }
            return;
        }
        Chunk chunk = payload.chunk();
        if (chunk.kind() != KIND_REQUEST) {
            return;
        }
        var assembler = SERVER_ASSEMBLERS.computeIfAbsent(player.getUUID(),
                key -> new ChunkAssembler(SERVER_MAX_BYTES, SERVER_MAX_CHUNKS));
        byte[] gzip;
        try {
            gzip = assembler.accept(chunk);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Dropped Match & Patch transfer from {}: {}", player.getGameProfile().getName(), e.getMessage());
            sendResponse(player.server, player, new UiSyncPayload.ActionResponse(false, "Request rejected: " + e.getMessage(), false, null));
            return;
        }
        if (gzip == null) {
            return;
        }
        // Decoding and the action itself run on the session worker, never on the tick thread.
        NeoForgeSessionService.get(player.server).handleUpload(player, gzip);
    }

    public static boolean canReceive(ServerPlayer player) {
        return player.connection.hasChannel(S2CChunk.TYPE);
    }

    /** Safe from any thread: encodes and splits on the caller, then sends (the connection queues packets on its event loop). */
    public static void sendOpen(ServerPlayer player, UiSyncPayload.OpenUiPayload payload) {
        sendS2C(player, KIND_OPEN, payload);
    }

    /** Safe from any thread. Vanilla clients get the message in chat, on the server thread. */
    public static void sendResponse(MinecraftServer server, ServerPlayer player, UiSyncPayload.ActionResponse response) {
        if (player.hasDisconnected()) {
            return;
        }
        if (!canReceive(player)) {
            String text = response.message() == null ? "" : response.message();
            server.execute(() -> player.sendSystemMessage(Component.literal(text)));
            return;
        }
        sendS2C(player, KIND_RESPONSE, response);
    }

    private static void sendS2C(ServerPlayer player, byte kind, Object value) {
        List<byte[]> chunks = PayloadCodec.splitChunks(PayloadCodec.encodeGzip(value), S2C_CHUNK_BYTES);
        if (player.hasDisconnected()) {
            return;
        }
        int id = TRANSFER_IDS.incrementAndGet();
        for (int i = 0; i < chunks.size(); i++) {
            PacketDistributor.sendToPlayer(player, new S2CChunk(new Chunk(id, kind, i, chunks.size(), chunks.get(i))));
        }
    }

    /** Builds serverbound chunks; the client sends them. */
    public static List<C2SChunk> requestChunks(UiSyncPayload.ActionRequest request) {
        List<byte[]> chunks = PayloadCodec.splitChunks(PayloadCodec.encodeGzip(request), C2S_CHUNK_BYTES);
        int id = TRANSFER_IDS.incrementAndGet();
        var result = new java.util.ArrayList<C2SChunk>();
        for (int i = 0; i < chunks.size(); i++) {
            result.add(new C2SChunk(new Chunk(id, KIND_REQUEST, i, chunks.size(), chunks.get(i))));
        }
        return result;
    }
}
