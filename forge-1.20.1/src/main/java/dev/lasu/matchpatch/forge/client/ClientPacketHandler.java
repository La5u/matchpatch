package dev.lasu.matchpatch.forge.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.forge.ChunkAssembler;
import dev.lasu.matchpatch.forge.ForgeNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

/** Called on the network thread, so large payloads are decoded without freezing the game. */
public final class ClientPacketHandler {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ChunkAssembler OPEN = new ChunkAssembler(ForgeNetwork.MAX_CHUNKS, PayloadCodec.MAX_JSON_BYTES);
    private static final ChunkAssembler RESULT = new ChunkAssembler(ForgeNetwork.MAX_CHUNKS, PayloadCodec.MAX_JSON_BYTES);

    /** The screen that sent the request in flight. Only used on the client thread. */
    private static MatchPatchScreen awaiting;

    /** Unbound by default, so it cannot take a key another mod uses. */
    private static final KeyMapping OPEN_KEY = new KeyMapping("key.matchpatch.open", InputConstants.UNKNOWN.getValue(),
            "key.categories.matchpatch");

    private ClientPacketHandler() {}

    public static void registerClientEvents() {
        MinecraftForge.EVENT_BUS.addListener(ClientPacketHandler::onLoggingOut);
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) openWhenPressed();
        });
        FMLJavaModLoadingContext.get().getModEventBus()
                .addListener((RegisterKeyMappingsEvent event) -> event.register(OPEN_KEY));
    }

    private static void openWhenPressed() {
        while (OPEN_KEY.consumeClick()) {
            var player = Minecraft.getInstance().player;
            if (player != null) player.connection.sendCommand("mp");
        }
    }

    private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        OPEN.clear();
        RESULT.clear();
        awaiting = null;
    }

    /** Remembers which screen asked, so that a reply cannot land on a screen that was closed or reopened since. */
    static void expect(MatchPatchScreen screen) {
        awaiting = screen;
    }

    public static void open(ForgeNetwork.Chunk chunk) {
        Minecraft minecraft = Minecraft.getInstance();
        try {
            byte[] bytes = OPEN.accept(chunk);
            if (bytes != null) {
                OpenUiPayload payload = PayloadCodec.decodeGzip(bytes, OpenUiPayload.class);
                minecraft.execute(() -> {
                    // A second /mp must not discard edits that the first screen already holds.
                    if (minecraft.screen instanceof MatchPatchScreen shown && shown.hasUnsavedEdits()) return;
                    minecraft.setScreen(new MatchPatchScreen(payload));
                });
            }
        } catch (IllegalArgumentException e) {
            LOGGER.error("Could not read the Match & Patch report", e);
            minecraft.execute(() -> chat("Could not read the Match & Patch report. See the client log.", false));
        }
    }

    public static void result(ForgeNetwork.Chunk chunk) {
        ActionResponse response;
        try {
            byte[] bytes = RESULT.accept(chunk);
            if (bytes == null) {
                return;
            }
            response = PayloadCodec.decodeGzip(bytes, ActionResponse.class);
        } catch (IllegalArgumentException e) {
            LOGGER.error("Could not read the Match & Patch response", e);
            response = new ActionResponse(false, "Could not read the server's response. Reopen this screen.", false, null);
        }
        ActionResponse result = response;
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            MatchPatchScreen requester = awaiting;
            awaiting = null;
            if (minecraft.screen instanceof MatchPatchScreen screen) {
                if (screen == requester) {
                    screen.onResponse(result);
                } else {
                    LOGGER.info("Dropped a stale Match & Patch response: {}", result.message());
                }
            } else {
                chat(result.message(), result.ok());
            }
        });
    }

    private static void chat(String message, boolean ok) {
        Minecraft.getInstance().gui.getChat().addMessage(Component.literal(message)
                .withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.RED));
    }
}
