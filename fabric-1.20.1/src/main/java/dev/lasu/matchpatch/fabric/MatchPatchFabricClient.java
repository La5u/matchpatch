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
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static dev.lasu.matchpatch.fabric.FabricNetwork.CHANNEL_ID;

public final class MatchPatchFabricClient implements ClientModInitializer {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<ClientPacketListener, Inbox> INBOXES = new ConcurrentHashMap<>();

    /** Unbound by default, so it cannot take a key another mod uses. */
    private static final KeyMapping OPEN_KEY = new KeyMapping("key.matchpatch.open", InputConstants.UNKNOWN.getValue(),
            "key.categories.matchpatch");

    private static final class Inbox {
        final ChunkAssembler open = new ChunkAssembler(FabricNetwork.MAX_CHUNKS, PayloadCodec.MAX_JSON_BYTES);
        final ChunkAssembler result = new ChunkAssembler(FabricNetwork.MAX_CHUNKS, PayloadCodec.MAX_JSON_BYTES);
        // Only used on the client thread.
        MatchPatchScreen awaiting;
    }

    @Override
    public void onInitializeClient() {
        KeyBindingHelper.registerKeyBinding(OPEN_KEY);
        ClientTickEvents.END_CLIENT_TICK.register(client -> openWhenPressed());
        ClientPlayConnectionEvents.INIT.register((handler, client) -> INBOXES.put(handler, new Inbox()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            var inbox = INBOXES.remove(handler);
            if (inbox != null) {
                inbox.open.clear();
                inbox.result.clear();
                client.execute(() -> inbox.awaiting = null);
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(CHANNEL_ID, (client, handler, buffer, sender) -> {
            var inbox = INBOXES.get(handler);
            if (inbox == null) {
                return;
            }
            int type = -1;
            try {
                type = buffer.readVarInt();
                switch (type) {
                    case FabricNetwork.OPEN -> {
                        byte[] bytes = inbox.open.accept(FabricNetwork.Chunk.read(buffer, FabricNetwork.TO_CLIENT_CHUNK));
                        if (bytes != null) {
                            var payload = PayloadCodec.decodeGzip(bytes, OpenUiPayload.class);
                            client.execute(() -> {
                                // A second /mp must not discard edits that the first screen already holds.
                                if (connected(client, handler, inbox)
                                        && !(client.screen instanceof MatchPatchScreen open && open.hasUnsavedEdits())) {
                                    client.setScreen(new MatchPatchScreen(payload));
                                }
                            });
                        }
                    }
                    case FabricNetwork.RESULT -> {
                        byte[] bytes = inbox.result.accept(FabricNetwork.Chunk.read(buffer, FabricNetwork.TO_CLIENT_CHUNK));
                        if (bytes != null) {
                            deliver(client, handler, inbox, PayloadCodec.decodeGzip(bytes, ActionResponse.class));
                        }
                    }
                    default -> throw new IllegalArgumentException("Unknown Match & Patch packet type " + type);
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Could not read the Match & Patch packet", e);
                if (type != FabricNetwork.OPEN) {
                    inbox.result.clear();
                    deliver(client, handler, inbox,
                            new ActionResponse(false, "Could not read the server's response.", false, null));
                } else {
                    inbox.open.clear();
                    client.execute(() -> {
                        if (connected(client, handler, inbox)) {
                            chat(client, "Could not read the Match & Patch report. See the client log.", false);
                        }
                    });
                }
            }
        });
    }

    private static void openWhenPressed() {
        while (OPEN_KEY.consumeClick()) {
            var player = Minecraft.getInstance().player;
            if (player != null) player.connection.sendCommand("mp");
        }
    }

    static void sendAction(Minecraft client, MatchPatchScreen screen, ActionRequest request) {
        var connection = client.getConnection();
        var inbox = connection == null ? null : INBOXES.get(connection);
        if (inbox == null || !ClientPlayNetworking.canSend(CHANNEL_ID)) {
            throw new IllegalArgumentException("The server's Match & Patch channel is unavailable.");
        }
        if (inbox.awaiting != null) {
            throw new IllegalArgumentException("The server is still processing the previous Match & Patch action.");
        }
        FabricNetwork.send(FabricNetwork.ACTION, PayloadCodec.encodeGzip(request), FabricNetwork.TO_SERVER_CHUNK,
                buffer -> ClientPlayNetworking.send(CHANNEL_ID, buffer));
        inbox.awaiting = screen;
    }

    private static boolean connected(Minecraft client, ClientPacketListener handler, Inbox inbox) {
        return client.getConnection() == handler && INBOXES.get(handler) == inbox;
    }

    private static void deliver(Minecraft client, ClientPacketListener handler, Inbox inbox, ActionResponse response) {
        client.execute(() -> {
            if (!connected(client, handler, inbox)) {
                return;
            }
            var requester = inbox.awaiting;
            inbox.awaiting = null;
            if (requester != null && client.screen == requester) {
                requester.onResponse(response);
            } else {
                chat(client, response.message(), response.ok());
            }
        });
    }

    private static void chat(Minecraft client, String message, boolean ok) {
        if (message != null) {
            client.gui.getChat().addMessage(Component.literal(message).withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.RED));
        }
    }
}
