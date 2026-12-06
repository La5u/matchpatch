package dev.lasu.compatlens.forge;

import com.mojang.logging.LogUtils;
import dev.lasu.compatlens.core.analyze.GapAnalyzer;
import dev.lasu.compatlens.core.analyze.Summary;
import dev.lasu.compatlens.core.model.RegistrySnapshot;
import dev.lasu.compatlens.core.server.CompatHttpServer;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

import java.io.IOException;

@Mod("compatlens")
public final class CompatLensForge {
    private static final Logger LOGGER = LogUtils.getLogger();

    private CompatHttpServer httpServer;
    private RegistrySnapshot snapshot;
    private Summary summary;

    public CompatLensForge() {
        MinecraftForge.EVENT_BUS.addListener(this::registerCommands);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStopping);
    }

    private void registerCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("compatlens")
                .requires(source -> source.hasPermission(2))
                .executes(context -> open(context.getSource()))
                .then(Commands.literal("open").executes(context -> open(context.getSource())))
                .then(Commands.literal("status").executes(context -> status(context.getSource())))
                .then(Commands.literal("stop").executes(context -> stop(context.getSource()))));
    }

    private int open(CommandSourceStack source) {
        try {
            RegistrySnapshot liveSnapshot = ForgeRegistryExtractor.extract(source.getServer());
            closeHttpServer();
            httpServer = new CompatHttpServer(liveSnapshot, new ForgePackApplier(source.getServer(), liveSnapshot));
            try {
                httpServer.start();
            } catch (RuntimeException e) {
                closeHttpServer();
                throw e;
            }
            snapshot = liveSnapshot;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Could not start CompatLens", e);
            source.sendFailure(Component.literal("Could not start CompatLens. See the server log."));
            return 0;
        }

        Component link = serverLink();
        source.sendSuccess(() -> Component.literal("Open CompatLens at ").append(link), false);
        return 1;
    }

    private int status(CommandSourceStack source) {
        if (httpServer == null) {
            source.sendSuccess(() -> Component.literal("CompatLens is stopped."), false);
            return 0;
        }
        if (summary == null) {
            summary = GapAnalyzer.analyze(snapshot).summary();
        }

        Component link = serverLink();
        String counts = ("%nScanned %d mods, %d items and %d recipes."
                + "%n%d untagged items, %d hardcoded recipe findings, %d duplicate groups, %d wood gaps."
                + "%nHealth score %d/100.").formatted(summary.modsScanned(), summary.itemsScanned(),
                summary.recipesScanned(), summary.untaggedCount(), summary.hardcodedRecipeCount(),
                summary.duplicateGroupCount(), summary.woodGapCount(), summary.healthScore());
        source.sendSuccess(() -> Component.literal("CompatLens is running at ").append(link).append(counts), false);
        return 1;
    }

    private int stop(CommandSourceStack source) {
        if (httpServer == null) {
            source.sendSuccess(() -> Component.literal("CompatLens is already stopped."), false);
            return 0;
        }
        closeHttpServer();
        source.sendSuccess(() -> Component.literal("CompatLens stopped."), false);
        return 1;
    }

    private Component serverLink() {
        String url = "http://127.0.0.1:" + httpServer.getPort() + "/";
        return Component.literal(url).withStyle(style -> style
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url)));
    }

    private void onServerStopping(ServerStoppingEvent event) {
        closeHttpServer();
    }

    private void closeHttpServer() {
        if (httpServer != null) {
            httpServer.close();
            httpServer = null;
            snapshot = null;
            summary = null;
        }
    }
}
