package dev.lasu.matchpatch.neoforge;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.analyze.GapAnalyzer;
import dev.lasu.matchpatch.core.analyze.Summary;
import dev.lasu.matchpatch.core.server.ApplyResult;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

@Mod("matchpatch")
public final class MatchPatchNeoForge {
    private static final Logger LOGGER = LogUtils.getLogger();

    public MatchPatchNeoForge(IEventBus modBus) {
        NeoForgeNetwork.register(modBus);
        NeoForge.EVENT_BUS.addListener(this::registerCommands);
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> NeoForgeSessionService.shutdown());
    }

    private void registerCommands(RegisterCommandsEvent event) {
        var dispatcher = event.getDispatcher();
        var matchpatch = dispatcher.register(Commands.literal("matchpatch")
                .requires(source -> source.hasPermission(2))
                .executes(context -> open(context.getSource()))
                .then(Commands.literal("open").executes(context -> open(context.getSource())))
                .then(Commands.literal("status").executes(context -> status(context.getSource())))
                .then(Commands.literal("undo").executes(context -> change(context.getSource(), "Undo",
                        applier -> applier.undo())))
                .then(Commands.literal("reset").executes(context -> change(context.getSource(), "Reset",
                        applier -> applier.reset()))));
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
        try {
            NeoForgeSessionService.get(source.getServer()).open(player);
            return 1;
        } catch (Exception e) {
            LOGGER.error("Could not open Match & Patch", e);
            source.sendFailure(Component.literal("Could not open Match & Patch: " + e.getMessage()));
            return 0;
        }
    }

    private int status(CommandSourceStack source) {
        try {
            Summary summary = GapAnalyzer.analyze(NeoForgeRegistryExtractor.extract(source.getServer())).summary();
            source.sendSuccess(() -> Component.literal(
                    "Match & Patch: scanned %d mods, %d items, and %d recipes.\n".formatted(
                            summary.modsScanned(), summary.itemsScanned(), summary.recipesScanned())
                    + "%d untagged items, %d hardcoded recipes, %d duplicate groups, %d wood gaps, %d collisions, %d broken tags.\n"
                            .formatted(summary.untaggedCount(), summary.hardcodedRecipeCount(),
                                    summary.duplicateGroupCount(), summary.woodGapCount(),
                                    summary.collisionCount(), summary.brokenTagCount())
                    + "Health score %d/100.".formatted(summary.healthScore())), false);
            return 1;
        } catch (RuntimeException e) {
            LOGGER.error("Match & Patch scan failed", e);
            source.sendFailure(Component.literal("Scan failed: " + e.getMessage()));
            return 0;
        }
    }

    /** Undo and reset reload resources on the server thread, so they run on a worker. */
    private int change(CommandSourceStack source, String label,
                       Function<dev.lasu.matchpatch.core.server.PersistentPackApplier, ApplyResult> action) {
        MinecraftServer server = source.getServer();
        NeoForgeSessionService service = NeoForgeSessionService.get(server);
        dev.lasu.matchpatch.core.server.PersistentPackApplier applier;
        try {
            applier = service.applierFor(service.scan());
        } catch (Exception e) {
            source.sendFailure(Component.literal(label + " failed: " + e.getMessage()));
            return 0;
        }
        CompletableFuture.supplyAsync(() -> action.apply(applier)).whenComplete((result, error) -> server.execute(() -> {
            if (error != null) {
                Throwable cause = error.getCause() == null ? error : error.getCause();
                source.sendFailure(Component.literal(label + " failed: " + cause.getMessage()));
            } else {
                source.sendSuccess(() -> Component.literal(label + " done; " + result.writtenFiles().size()
                        + " Match & Patch files active."), true);
            }
        }));
        return 1;
    }
}
