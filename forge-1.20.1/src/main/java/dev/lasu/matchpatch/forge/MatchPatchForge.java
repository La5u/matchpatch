package dev.lasu.matchpatch.forge;

import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import dev.lasu.matchpatch.forge.client.ClientPacketHandler;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkConstants;

@Mod("matchpatch")
public final class MatchPatchForge {
    public MatchPatchForge() {
        ModLoadingContext.get().registerExtensionPoint(IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(() -> NetworkConstants.IGNORESERVERONLY,
                        (remote, isServer) -> true));
        ForgeNetwork.register();
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> ClientPacketHandler::registerClientEvents);
        MinecraftForge.EVENT_BUS.addListener(this::registerCommands);
        MinecraftForge.EVENT_BUS.addListener(this::onLogout);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStopping);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStarted);
    }

    private void onServerStarted(ServerStartedEvent event) {
        var out = dev.lasu.matchpatch.core.selftest.SelfTest.outputDir();
        if (out != null) {
            ForgeSessionService.get(event.getServer()).selfTest(out);
        }
    }

    private void registerCommands(RegisterCommandsEvent event) {
        var dispatcher = event.getDispatcher();
        var matchpatch = dispatcher.register(Commands.literal("matchpatch")
                .requires(source -> source.hasPermission(ForgeNetwork.PERMISSION_LEVEL))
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
        if (!ForgeNetwork.canOpen(player)) {
            source.sendSuccess(() -> Component.literal("Install Match & Patch on your client to open its screen."), false);
            return status(source);
        }
        ForgeSessionService.get(source.getServer()).open(player);
        return 1;
    }

    private static int audit(CommandSourceStack source, String input) {
        ForgeSessionService.get(source.getServer()).audit(source, input);
        return 1;
    }

    private static int status(CommandSourceStack source) {
        ForgeSessionService.get(source.getServer()).status(source);
        return 1;
    }

    private static int change(CommandSourceStack source, ActionType type) {
        ForgeSessionService.get(source.getServer()).runCommand(source, type);
        return 1;
    }

    private void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        ForgeNetwork.forget(event.getEntity().getUUID());
    }

    private void onServerStopping(ServerStoppingEvent event) {
        ForgeSessionService.stop();
        ForgeNetwork.clear();
    }
}
