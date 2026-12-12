package dev.lasu.matchpatch.fabric;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.commands.Commands;

/**
 * Read-only Fabric 26.2 entrypoint for Match & Patch.
 * Registers operator-only diagnostic commands without any world writes or pack applier.
 */
public final class MatchPatchFabricMod implements ModInitializer {
    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STOPPING.register(FabricServerSession::shutdown);
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resourceManager, success) -> {
            if (success) {
                FabricServerSession.invalidateCache(server);
            }
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            var matchpatch = dispatcher.register(Commands.literal("matchpatch")
                    .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                    .executes(ctx -> {
                        FabricServerSession.get(ctx.getSource().getServer()).status(ctx.getSource(), true);
                        return 1;
                    })
                    .then(Commands.literal("status").executes(ctx -> {
                        FabricServerSession.get(ctx.getSource().getServer()).status(ctx.getSource(), true);
                        return 1;
                    }))
                    .then(Commands.literal("scan").executes(ctx -> {
                        FabricServerSession.get(ctx.getSource().getServer()).status(ctx.getSource(), true);
                        return 1;
                    }))
                    .then(Commands.literal("diagnose")
                            .then(Commands.argument("target", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        String target = StringArgumentType.getString(ctx, "target");
                                        FabricServerSession.get(ctx.getSource().getServer()).diagnose(ctx.getSource(), target);
                                        return 1;
                                    })))
                    .then(Commands.literal("trace")
                            .then(Commands.argument("target", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        String target = StringArgumentType.getString(ctx, "target");
                                        FabricServerSession.get(ctx.getSource().getServer()).trace(ctx.getSource(), target);
                                        return 1;
                                    })))
                    .then(Commands.literal("sources").executes(ctx -> {
                        FabricServerSession.get(ctx.getSource().getServer()).sources(ctx.getSource());
                        return 1;
                    }))
                    .then(Commands.literal("matrix")
                            .executes(ctx -> {
                                FabricServerSession.get(ctx.getSource().getServer()).matrix(ctx.getSource(), "");
                                return 1;
                            })
                            .then(Commands.argument("mods", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        String mods = StringArgumentType.getString(ctx, "mods");
                                        FabricServerSession.get(ctx.getSource().getServer()).matrix(ctx.getSource(), mods);
                                        return 1;
                                    })))
                    .then(Commands.literal("conflicts")
                            .executes(ctx -> {
                                FabricServerSession.get(ctx.getSource().getServer()).conflicts(ctx.getSource(), "");
                                return 1;
                            })
                            .then(Commands.argument("filter", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        String filter = StringArgumentType.getString(ctx, "filter");
                                        FabricServerSession.get(ctx.getSource().getServer()).conflicts(ctx.getSource(), filter);
                                        return 1;
                                    }))));

            dispatcher.register(Commands.literal("mp")
                    .requires(matchpatch.getRequirement())
                    .executes(matchpatch.getCommand())
                    .redirect(matchpatch));
        });
    }
}
