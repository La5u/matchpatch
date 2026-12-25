package dev.lasu.matchpatch.fabric;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.slf4j.Logger;

import java.util.HashMap;
import java.util.Map;

public final class MatchPatchFabricMod implements ModInitializer {
    private static final Logger LOGGER = LogUtils.getLogger();
    private final Map<ServerGamePacketListenerImpl, FabricChunkPayload.Assembler> uploads = new HashMap<>();

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.playS2C().register(FabricChunkPayload.S2C, FabricChunkPayload.S2C_CODEC);
        PayloadTypeRegistry.playC2S().register(FabricChunkPayload.C2S, FabricChunkPayload.C2S_CODEC);
        ServerPlayNetworking.registerGlobalReceiver(FabricChunkPayload.C2S, this::receive);
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> uploads.remove(handler));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            var out = dev.lasu.matchpatch.core.selftest.SelfTest.outputDir();
            if (out != null) FabricServerSession.get(server).selfTest(out);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            uploads.clear();
            FabricServerSession.shutdown(server);
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            var matchpatch = dispatcher.register(Commands.literal("matchpatch")
                    .requires(source -> source.hasPermission(2))
                    .executes(context -> open(context.getSource()))
                    .then(Commands.literal("open").executes(context -> open(context.getSource())))
                    .then(Commands.literal("status").executes(context -> status(context.getSource())))
                    .then(Commands.literal("report").executes(context -> audit(context.getSource(), "report")))
                    .then(Commands.literal("baseline").executes(context -> audit(context.getSource(), "baseline")))
                    .then(Commands.literal("sources").executes(context -> audit(context.getSource(), "sources")))
                    .then(Commands.literal("matrix").executes(context -> audit(context.getSource(), "matrix"))
                            .then(Commands.argument("value", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                    .executes(context -> audit(context.getSource(), "matrix " + context.getArgument("value", String.class)))))
                    .then(Commands.literal("simulate").executes(context -> audit(context.getSource(), "simulate")))
                    .then(Commands.literal("trace")
                            .then(Commands.argument("value", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                    .executes(context -> audit(context.getSource(), "trace " + context.getArgument("value", String.class)))))
                    .then(Commands.literal("compare").executes(context -> audit(context.getSource(), "compare")))
                    .then(Commands.literal("ignore")
                            .then(Commands.argument("value", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                    .executes(context -> audit(context.getSource(), "ignore " + context.getArgument("value", String.class)))))
                    .then(Commands.literal("unignore")
                            .then(Commands.argument("value", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                    .executes(context -> audit(context.getSource(), "unignore " + context.getArgument("value", String.class)))))
                    .then(Commands.literal("target").executes(context -> audit(context.getSource(), "target"))
                            .then(Commands.argument("value", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                    .executes(context -> audit(context.getSource(), "target " + context.getArgument("value", String.class)))))
                    .then(Commands.literal("undo").executes(context -> change(context.getSource(), ActionType.UNDO)))
                    .then(Commands.literal("undo-config").executes(context -> change(context.getSource(), ActionType.UNDO_COMPANION_CONFIG)))
                    .then(Commands.literal("reset").executes(context -> change(context.getSource(), ActionType.RESET))));
            dispatcher.register(Commands.literal("mp")
                    .requires(matchpatch.getRequirement())
                    .executes(matchpatch.getCommand())
                    .redirect(matchpatch));
        });
    }

    private int open(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return status(source);
        }
        if (!ServerPlayNetworking.canSend(player, FabricChunkPayload.S2C)) {
            source.sendFailure(Component.literal("Install Match & Patch on your client to open the in-game editor."));
            return status(source);
        }
        FabricServerSession.get(source.getServer()).open(player);
        return 1;
    }

    private int audit(CommandSourceStack source, String input) {
        FabricServerSession.get(source.getServer()).audit(source, input);
        return 1;
    }

    private int status(CommandSourceStack source) {
        FabricServerSession.get(source.getServer()).status(source);
        return 1;
    }

    private int change(CommandSourceStack source, ActionType type) {
        FabricServerSession.get(source.getServer()).runCommand(source, type);
        return 1;
    }

    private void receive(FabricChunkPayload chunk, ServerPlayNetworking.Context context) {
        ServerPlayer player = context.player();
        MinecraftServer server = context.server();
        if (player.hasDisconnected() || !server.isRunning() || chunk.kind() != FabricChunkPayload.REQUEST) {
            return;
        }
        if (!player.hasPermissions(2)) {
            uploads.remove(player.connection);
            if (chunk.index() == chunk.total() - 1) {
                sendResponse(server, player, new ActionResponse(false, "Match & Patch needs permission level 2.", false, null));
            }
            return;
        }
        var assembler = uploads.computeIfAbsent(player.connection,
                connection -> new FabricChunkPayload.Assembler(FabricChunkPayload.C2S));
        try {
            byte[] gzip = assembler.accept(chunk);
            if (gzip != null) {
                uploads.remove(player.connection);
                FabricServerSession.get(server).handleUpload(player, gzip);
            }
        } catch (IllegalArgumentException e) {
            uploads.remove(player.connection);
            LOGGER.warn("Dropped Match & Patch transfer from {}: {}", player.getGameProfile().getName(), e.getMessage());
            sendResponse(server, player, new ActionResponse(false, "Request rejected: " + e.getMessage(), false, null));
        }
    }

    static void sendOpen(MinecraftServer server, ServerPlayer player, OpenUiPayload payload) {
        send(server, player, FabricChunkPayload.OPEN, payload, null);
    }

    static void sendResponse(MinecraftServer server, ServerPlayer player, ActionResponse response) {
        try {
            send(server, player, FabricChunkPayload.RESPONSE, response, response.message());
        } catch (IllegalArgumentException e) {
            String message = response.message() + " The refreshed editor data exceeds the network limit. Reopen /mp to refresh.";
            send(server, player, FabricChunkPayload.RESPONSE, new ActionResponse(response.ok(), message,
                    response.restartRequired(), null), message);
        }
    }

    private static void send(MinecraftServer server, ServerPlayer player, byte kind, Object value, String chatFallback) {
        var chunks = FabricChunkPayload.encode(FabricChunkPayload.S2C, kind, value);
        server.execute(() -> {
            if (player.hasDisconnected()) {
                return;
            }
            if (ServerPlayNetworking.canSend(player, FabricChunkPayload.S2C)) {
                chunks.forEach(chunk -> ServerPlayNetworking.send(player, chunk));
            } else if (chatFallback != null) {
                player.sendSystemMessage(Component.literal(chatFallback));
            }
        });
    }
}
