package dev.lasu.matchpatch.neoforge;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;

@Mod("matchpatch")
public final class MatchPatchNeoForge {
    private static final Logger LOGGER = LogUtils.getLogger();

    public MatchPatchNeoForge(IEventBus modBus) {
        NeoForgeNetwork.register(modBus);
        NeoForge.EVENT_BUS.addListener(this::registerCommands);
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> NeoForgeSessionService.shutdown());
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> {
            var out = dev.lasu.matchpatch.core.selftest.SelfTest.outputDir();
            if (out != null) NeoForgeSessionService.get(event.getServer()).selfTest(out);
        });
        if (FMLEnvironment.dist.isClient()) {
            dev.lasu.matchpatch.neoforge.client.ClientPacketHandler.registerClientEvents(modBus);
        }
    }

    private void registerCommands(RegisterCommandsEvent event) {
        var dispatcher = event.getDispatcher();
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
    }

    private int open(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return status(source);
        }
        if (!NeoForgeNetwork.canReceive(player)) {
            source.sendFailure(Component.literal("Install Match & Patch on your client to open the in-game editor."));
            return status(source);
        }
        NeoForgeSessionService.get(source.getServer()).open(player);
        return 1;
    }

    private int audit(CommandSourceStack source, String input) {
        NeoForgeSessionService.get(source.getServer()).audit(source, input);
        return 1;
    }

    private int status(CommandSourceStack source) {
        NeoForgeSessionService.get(source.getServer()).status(source);
        return 1;
    }

    /** Undo and reset share the session worker with the UI, so they never race an apply. */
    private int change(CommandSourceStack source, ActionType type) {
        NeoForgeSessionService.get(source.getServer()).runCommand(source, type);
        return 1;
    }
}
