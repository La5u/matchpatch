package dev.lasu.matchpatch.neoforge.client;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload;
import dev.lasu.matchpatch.neoforge.NeoForgeNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Client-only. Loaded only behind a Dist.CLIENT check. */
public final class ClientPacketHandler {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** One assembler per kind, so an open payload and a response can never corrupt each other. */
    private static final Map<Byte, NeoForgeNetwork.ChunkAssembler> ASSEMBLERS = new ConcurrentHashMap<>();
    /** The screen waiting for an answer; responses for any other screen go to chat. Render thread only. */
    private static MatchPatchScreen requester;

    private ClientPacketHandler() {}

    public static void registerClientEvents() {
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            ASSEMBLERS.clear();
            requester = null;
        });
    }

    public static void onChunk(NeoForgeNetwork.Chunk chunk, IPayloadContext context) {
        byte kind = chunk.kind();
        if (kind != NeoForgeNetwork.KIND_OPEN && kind != NeoForgeNetwork.KIND_RESPONSE) {
            return;
        }
        byte[] gzip;
        try {
            gzip = ASSEMBLERS.computeIfAbsent(kind, key -> new NeoForgeNetwork.ChunkAssembler(
                    NeoForgeNetwork.CLIENT_MAX_BYTES, NeoForgeNetwork.CLIENT_MAX_CHUNKS)).accept(chunk);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Dropped Match & Patch transfer: {}", e.getMessage());
            return;
        }
        if (gzip == null) {
            return;
        }
        // Decompressing and parsing a large payload would hitch the render thread, so do it off-thread.
        CompletableFuture.supplyAsync(() -> kind == NeoForgeNetwork.KIND_OPEN
                        ? (Object) PayloadCodec.decodeGzip(gzip, UiSyncPayload.OpenUiPayload.class)
                        : PayloadCodec.decodeGzip(gzip, UiSyncPayload.ActionResponse.class))
                .whenComplete((value, error) -> Minecraft.getInstance().execute(() -> {
                    if (error != null) {
                        Throwable cause = error.getCause() == null ? error : error.getCause();
                        LOGGER.error("Could not read Match & Patch payload", cause);
                        chat("Match & Patch: could not read server data (" + cause.getMessage() + ")");
                    } else if (value instanceof UiSyncPayload.OpenUiPayload open) {
                        open(open);
                    } else if (value instanceof UiSyncPayload.ActionResponse response) {
                        respond(response);
                    }
                }));
    }

    private static void open(UiSyncPayload.OpenUiPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return;
        }
        if (minecraft.screen instanceof MatchPatchScreen screen) {
            screen.reopen(payload);
        } else {
            requester = null;
            minecraft.setScreen(new MatchPatchScreen(payload));
        }
    }

    private static void respond(UiSyncPayload.ActionResponse response) {
        MatchPatchScreen waiting = requester;
        requester = null;
        if (waiting != null && Minecraft.getInstance().screen == waiting && waiting.isWaiting()) {
            waiting.onResponse(response);
        } else {
            // The screen that asked is gone (closed or replaced), so never load stale state into a new one.
            chat("Match & Patch: " + response.message() + (response.restartRequired() ? " (restart required)" : ""));
        }
    }

    private static void chat(String text) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.literal(text), false);
    }

    static void send(MatchPatchScreen screen, UiSyncPayload.ActionRequest request) {
        requester = screen;
        for (NeoForgeNetwork.C2SChunk chunk : NeoForgeNetwork.requestChunks(request)) {
            PacketDistributor.sendToServer(chunk);
        }
    }
}
