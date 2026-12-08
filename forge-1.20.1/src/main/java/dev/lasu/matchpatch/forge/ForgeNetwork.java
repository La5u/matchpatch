package dev.lasu.matchpatch.forge;

import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.forge.client.ClientPacketHandler;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public final class ForgeNetwork {
    public static final int PERMISSION_LEVEL = 2;
    public static final int MAX_CHUNKS = 256;
    // Vanilla rejects custom payloads over 32767 bytes to the server and 1 MiB to the client.
    private static final int TO_SERVER_CHUNK = 30_000;
    private static final int TO_CLIENT_CHUNK = 256 * 1024;
    private static final int MAX_UPLOAD_BYTES = 8 * 1024 * 1024;
    private static final String PROTOCOL = "1";
    /** Accepts every version, including a missing channel, so clients without the mod can still join. */
    private static final SimpleChannel CHANNEL = NetworkRegistry.ChannelBuilder
            .named(new ResourceLocation("matchpatch", "ui"))
            .networkProtocolVersion(() -> PROTOCOL)
            .clientAcceptedVersions(version -> true)
            .serverAcceptedVersions(version -> true)
            .simpleChannel();
    private static final AtomicInteger TRANSFER_IDS = new AtomicInteger();
    /** Only used on the server thread. */
    private static final Map<UUID, ChunkAssembler> UPLOADS = new HashMap<>();

    public record Chunk(int transferId, int index, int total, byte[] data) {
        private void write(FriendlyByteBuf buffer) {
            buffer.writeVarInt(transferId).writeVarInt(index).writeVarInt(total).writeByteArray(data);
        }

        private static Chunk read(FriendlyByteBuf buffer, int maxBytes) {
            return new Chunk(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(), buffer.readByteArray(maxBytes));
        }
    }

    public record OpenUiS2C(Chunk chunk) {}

    public record ActionResultS2C(Chunk chunk) {}

    public record ActionRequestC2S(Chunk chunk) {}

    @FunctionalInterface
    private interface Packets {
        Object create(Chunk chunk);
    }

    private ForgeNetwork() {}

    static void register() {
        CHANNEL.registerMessage(0, OpenUiS2C.class, (packet, buffer) -> packet.chunk().write(buffer),
                buffer -> new OpenUiS2C(Chunk.read(buffer, TO_CLIENT_CHUNK)), (packet, context) -> {
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientPacketHandler.open(packet.chunk()));
                    context.get().setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(1, ActionResultS2C.class, (packet, buffer) -> packet.chunk().write(buffer),
                buffer -> new ActionResultS2C(Chunk.read(buffer, TO_CLIENT_CHUNK)), (packet, context) -> {
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientPacketHandler.result(packet.chunk()));
                    context.get().setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(2, ActionRequestC2S.class, (packet, buffer) -> packet.chunk().write(buffer),
                buffer -> new ActionRequestC2S(Chunk.read(buffer, TO_SERVER_CHUNK)), ForgeNetwork::receive,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }

    static boolean canOpen(ServerPlayer player) {
        return CHANNEL.isRemotePresent(player.connection.connection);
    }

    /** Takes an encoded OpenUiPayload, which can be large enough to keep its encoding off the server thread. */
    static void sendOpen(ServerPlayer player, byte[] payload) {
        send(PacketDistributor.PLAYER.with(() -> player), payload, TO_CLIENT_CHUNK, OpenUiS2C::new);
    }

    /** Takes an encoded ActionResponse. */
    static void sendResult(ServerPlayer player, byte[] response) {
        send(PacketDistributor.PLAYER.with(() -> player), response, TO_CLIENT_CHUNK, ActionResultS2C::new);
    }

    static void sendFailure(ServerPlayer player, String message) {
        sendResult(player, PayloadCodec.encodeGzip(new ActionResponse(false, message, false, null)));
    }

    /** Throws IllegalArgumentException when the request is larger than the server accepts. */
    public static void sendAction(ActionRequest request) {
        send(PacketDistributor.SERVER.noArg(), PayloadCodec.encodeGzip(request), TO_SERVER_CHUNK, ActionRequestC2S::new);
    }

    static void forget(UUID player) {
        UPLOADS.remove(player);
    }

    static void clear() {
        UPLOADS.clear();
    }

    private static void send(PacketDistributor.PacketTarget target, byte[] payload, int chunkBytes, Packets packets) {
        List<byte[]> chunks = PayloadCodec.splitChunks(payload, chunkBytes);
        if (chunks.size() > MAX_CHUNKS) {
            throw new IllegalArgumentException("Too much data to send (" + payload.length / 1024 + " KiB)");
        }
        int id = TRANSFER_IDS.incrementAndGet();
        for (int index = 0; index < chunks.size(); index++) {
            CHANNEL.send(target, packets.create(new Chunk(id, index, chunks.size(), chunks.get(index))));
        }
    }

    private static void receive(ActionRequestC2S packet, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        ServerPlayer player = context.getSender();
        context.enqueueWork(() -> {
            if (player != null) {
                receive(player, packet.chunk());
            }
        });
        context.setPacketHandled(true);
    }

    private static void receive(ServerPlayer player, Chunk chunk) {
        String error;
        if (!player.hasPermissions(PERMISSION_LEVEL)) {
            forget(player.getUUID());
            error = "Match & Patch needs permission level " + PERMISSION_LEVEL + ".";
        } else {
            try {
                byte[] payload = UPLOADS.computeIfAbsent(player.getUUID(),
                        id -> new ChunkAssembler(MAX_CHUNKS, MAX_UPLOAD_BYTES)).accept(chunk);
                if (payload != null) {
                    forget(player.getUUID());
                    ForgeSessionService.get(player.server).handle(player, payload);
                }
                return;
            } catch (IllegalArgumentException e) {
                forget(player.getUUID());
                error = e.getMessage() + ".";
            }
        }
        // The client waits for one answer per request, not one per chunk.
        if (chunk.index() == chunk.total() - 1) {
            sendFailure(player, error);
        }
    }
}
