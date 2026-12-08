package dev.lasu.matchpatch.forge.client;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.net.PayloadCodec;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.forge.ChunkAssembler;
import dev.lasu.matchpatch.forge.ForgeNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

/** Called on the network thread, so large payloads are decoded without freezing the game. */
public final class ClientPacketHandler {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ChunkAssembler OPEN = new ChunkAssembler(ForgeNetwork.MAX_CHUNKS, PayloadCodec.MAX_JSON_BYTES);
    private static final ChunkAssembler RESULT = new ChunkAssembler(ForgeNetwork.MAX_CHUNKS, PayloadCodec.MAX_JSON_BYTES);

    private ClientPacketHandler() {}

    public static void open(ForgeNetwork.Chunk chunk) {
        Minecraft minecraft = Minecraft.getInstance();
        try {
            byte[] bytes = OPEN.accept(chunk);
            if (bytes != null) {
                OpenUiPayload payload = PayloadCodec.decodeGzip(bytes, OpenUiPayload.class);
                minecraft.execute(() -> minecraft.setScreen(new MatchPatchScreen(payload)));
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
            if (minecraft.screen instanceof MatchPatchScreen screen) {
                screen.onResponse(result);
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
