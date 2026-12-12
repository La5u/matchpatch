package dev.lasu.matchpatch.fabric;

import com.mojang.brigadier.CommandDispatcher;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import static dev.lasu.matchpatch.fabric.FabricNetwork.CHANNEL_ID;

public final class MatchPatchFabricMod implements ModInitializer {
    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> registerCommands(dispatcher));
        ServerLifecycleEvents.SERVER_STARTED.register(FabricServerSession::start);
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            var out = dev.lasu.matchpatch.core.selftest.SelfTest.outputDir();
            if (out != null) FabricServerSession.current(server).selfTest(out);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            FabricServerSession.stop(server);
            FabricNetwork.clear();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> FabricNetwork.expireUploads());
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                server.execute(() -> FabricNetwork.forget(handler)));
        ServerPlayNetworking.registerGlobalReceiver(CHANNEL_ID, (server, player, handler, buffer, sender) -> {
            FabricNetwork.Chunk chunk;
            try {
                if (buffer.readVarInt() != FabricNetwork.ACTION) {
                    return;
                }
                chunk = FabricNetwork.Chunk.read(buffer, FabricNetwork.TO_SERVER_CHUNK);
            } catch (RuntimeException e) {
                server.execute(() -> {
                    FabricNetwork.forget(handler);
                    if (server.getPlayerList().getPlayer(player.getUUID()) == handler.player
                            && handler.player.hasPermissions(FabricNetwork.PERMISSION_LEVEL)) {
                        FabricNetwork.sendFailure(handler.player, "Invalid Match & Patch action packet.");
                    }
                });
                return;
            }
            server.execute(() -> {
                var session = FabricServerSession.current(server);
                if (session != null && server.getPlayerList().getPlayer(player.getUUID()) == handler.player) {
                    FabricNetwork.receive(handler, chunk, session);
                }
            });
        });
    }

    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        var matchpatch = dispatcher.register(Commands.literal("matchpatch")
                .requires(source -> source.hasPermission(FabricNetwork.PERMISSION_LEVEL))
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
    }

    private static int open(CommandSourceStack source) {
        var player = source.getPlayer();
        if (player == null) {
            return status(source);
        }
        if (!FabricNetwork.canOpen(player)) {
            source.sendSuccess(() -> Component.literal("Install Match & Patch on your client to open its screen."), false);
            return status(source);
        }
        var session = FabricServerSession.current(source.getServer());
        if (session == null) {
            return unavailable(source);
        }
        session.open(player);
        return 1;
    }

    private static int audit(CommandSourceStack source, String input) {
        var session = FabricServerSession.current(source.getServer());
        if (session == null) {
            return unavailable(source);
        }
        session.audit(source, input);
        return 1;
    }

    private static int status(CommandSourceStack source) {
        var session = FabricServerSession.current(source.getServer());
        if (session == null) {
            return unavailable(source);
        }
        session.status(source);
        return 1;
    }

    private static int change(CommandSourceStack source, ActionType type) {
        var session = FabricServerSession.current(source.getServer());
        if (session == null) {
            return unavailable(source);
        }
        session.runCommand(source, type);
        return 1;
    }

    private static int unavailable(CommandSourceStack source) {
        source.sendFailure(Component.literal("The Match & Patch server session is unavailable."));
        return 0;
    }
}
