package dev.lasu.matchpatch.neoforge.client;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.neoforge.NeoForgeNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;

/** Client-only. Loaded only behind a Dist.CLIENT check. */
public final class ClientPacketHandler {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final NeoForgeNetwork.ChunkAssembler ASSEMBLER =
            new NeoForgeNetwork.ChunkAssembler(NeoForgeNetwork.CLIENT_MAX_BYTES, NeoForgeNetwork.CLIENT_MAX_CHUNKS);

    private ClientPacketHandler() {}

    public static void onChunk(NeoForgeNetwork.Chunk chunk, IPayloadContext context) {
        byte[] gzip;
        try {
            gzip = ASSEMBLER.accept(chunk);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Dropped Match & Patch transfer: {}", e.getMessage());
            return;
        }
        if (gzip == null) {
            return;
        }
        byte kind = chunk.kind();
        context.enqueueWork(() -> {
            try {
                if (kind == NeoForgeNetwork.KIND_OPEN) {
                    open(PayloadCodec.decodeGzip(gzip, UiSyncPayload.OpenUiPayload.class));
                } else if (kind == NeoForgeNetwork.KIND_RESPONSE) {
                    respond(PayloadCodec.decodeGzip(gzip, UiSyncPayload.ActionResponse.class));
                }
            } catch (RuntimeException e) {
                LOGGER.error("Could not read Match & Patch payload", e);
                chat("Match & Patch: could not read server data (" + e.getMessage() + ")");
            }
        });
    }

    private static void open(UiSyncPayload.OpenUiPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof MatchPatchScreen screen) {
            screen.load(payload);
        } else {
            minecraft.setScreen(new MatchPatchScreen(payload));
        }
    }

    private static void respond(UiSyncPayload.ActionResponse response) {
        if (Minecraft.getInstance().screen instanceof MatchPatchScreen screen) {
            screen.onResponse(response);
        } else {
            chat("Match & Patch: " + response.message() + (response.restartRequired() ? " (restart required)" : ""));
        }
    }

    private static void chat(String text) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.literal(text), false);
    }

    public static void send(UiSyncPayload.ActionRequest request) {
        for (NeoForgeNetwork.C2SChunk chunk : NeoForgeNetwork.requestChunks(request)) {
            PacketDistributor.sendToServer(chunk);
        }
    }
}
