package dev.lasu.matchpatch.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class MatchPatchFabricClient implements ClientModInitializer {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ThreadPoolExecutor DECODER = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), runnable -> {
                Thread thread = new Thread(runnable, "Match & Patch payload decoder");
                thread.setDaemon(true);
                return thread;
            });
    private static final FabricChunkPayload.Assembler DOWNLOAD = new FabricChunkPayload.Assembler(FabricChunkPayload.S2C);
    /** Unbound by default, so it cannot take a key another mod uses. */
    private static final KeyMapping OPEN_KEY = new KeyMapping("key.matchpatch.open", InputConstants.UNKNOWN.getValue(),
            "key.categories.matchpatch");
    // Client thread only.
    private static MatchPatchScreen requester;

    @Override
    public void onInitializeClient() {
        KeyBindingHelper.registerKeyBinding(OPEN_KEY);
        ClientTickEvents.END_CLIENT_TICK.register(client -> openWhenPressed());
        ClientPlayNetworking.registerGlobalReceiver(FabricChunkPayload.S2C, MatchPatchFabricClient::receive);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            DOWNLOAD.reset();
            requester = null;
            DECODER.getQueue().clear();
        }));
    }

    private static void openWhenPressed() {
        while (OPEN_KEY.consumeClick()) {
            var player = Minecraft.getInstance().player;
            if (player != null) player.connection.sendCommand("mp");
        }
    }

    private static void receive(FabricChunkPayload chunk, ClientPlayNetworking.Context context) {
        Minecraft client = context.client();
        byte kind = chunk.kind();
        if (kind != FabricChunkPayload.OPEN && kind != FabricChunkPayload.RESPONSE) {
            return;
        }
        try {
            byte[] gzip = DOWNLOAD.accept(chunk);
            if (gzip == null) {
                return;
            }
            var connection = context.player().connection;
            DECODER.execute(() -> {
                try {
                    Object value = kind == FabricChunkPayload.OPEN
                            ? PayloadCodec.decodeGzip(gzip, OpenUiPayload.class)
                            : PayloadCodec.decodeGzip(gzip, ActionResponse.class);
                    client.execute(() -> {
                        if (client.getConnection() != connection || client.player == null) {
                            return;
                        }
                        if (value instanceof OpenUiPayload open) {
                            // A second /mp must not discard edits that the first screen already holds.
                            if (!(client.screen instanceof MatchPatchScreen shown && shown.hasUnsavedEdits())) {
                                client.setScreen(new MatchPatchScreen(open));
                            }
                        } else if (value instanceof ActionResponse response) {
                            respond(client, response);
                        }
                    });
                } catch (IllegalArgumentException e) {
                    client.execute(() -> {
                        if (client.getConnection() == connection) {
                            failed(client, kind, e);
                        }
                    });
                }
            });
        } catch (IllegalArgumentException | RejectedExecutionException e) {
            failed(client, kind, e);
        }
    }

    private static void failed(Minecraft client, byte kind, RuntimeException error) {
        LOGGER.warn("Could not read Match & Patch payload", error);
        String message = "Could not read Match & Patch server data.";
        if (kind == FabricChunkPayload.RESPONSE) {
            respond(client, new ActionResponse(false, message, false, null));
        } else {
            chat(client, message);
        }
    }

    private static void respond(Minecraft client, ActionResponse response) {
        MatchPatchScreen waiting = requester;
        requester = null;
        if (waiting != null && client.screen == waiting) {
            waiting.onResponse(response);
        } else {
            chat(client, response.message() + (response.restartRequired() ? " (restart required)" : ""));
        }
    }

    private static void chat(Minecraft client, String message) {
        if (client.player != null) {
            client.player.displayClientMessage(Component.literal("Match & Patch: " + message), false);
        }
    }

    static void send(MatchPatchScreen screen, ActionRequest request) {
        if (requester != null) {
            throw new IllegalArgumentException("Match & Patch is still waiting for a server response.");
        }
        if (!ClientPlayNetworking.canSend(FabricChunkPayload.C2S)) {
            throw new IllegalArgumentException("This server cannot receive Match & Patch requests.");
        }
        var chunks = FabricChunkPayload.encode(FabricChunkPayload.C2S, FabricChunkPayload.REQUEST, request);
        chunks.forEach(ClientPlayNetworking::send);
        requester = screen;
    }
}
