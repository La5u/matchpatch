package dev.lasu.matchpatch.forge;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.analyze.Summary;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.server.CompatHttpServer;
import dev.lasu.matchpatch.core.server.JarIconExtractor;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkConstants;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Function;

@Mod("matchpatch")
public final class MatchPatchForge {
    private static final Logger LOGGER = LogUtils.getLogger();

    private CompatHttpServer httpServer;

    public MatchPatchForge() {
        ModLoadingContext.get().registerExtensionPoint(IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(() -> NetworkConstants.IGNORESERVERONLY,
                        (remote, isServer) -> true));
        MinecraftForge.EVENT_BUS.addListener(this::registerCommands);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStopping);
    }

    private void registerCommands(RegisterCommandsEvent event) {
        var dispatcher = event.getDispatcher();
        var matchpatch = dispatcher.register(Commands.literal("matchpatch")
                .requires(source -> source.hasPermission(2))
                .executes(context -> open(context.getSource()))
                .then(Commands.literal("open").executes(context -> open(context.getSource())))
                .then(Commands.literal("status").executes(context -> status(context.getSource())))
                .then(Commands.literal("stop").executes(context -> stop(context.getSource()))));
        dispatcher.register(Commands.literal("mp")
                .requires(matchpatch.getRequirement())
                .executes(matchpatch.getCommand())
                .redirect(matchpatch));
    }

    private int open(CommandSourceStack source) {
        try {
            if (httpServer == null) {
                RegistrySnapshot liveSnapshot = ForgeRegistryExtractor.extract(source.getServer());
                httpServer = new CompatHttpServer(liveSnapshot, ForgePackApplier.create(source.getServer(), liveSnapshot),
                        new JarIconExtractor(ModList.get().getModFiles().stream()
                                .<Function<String, Path>>map(file -> file.getFile()::findResource)
                                .toList(), MinecraftServer.class));
                try {
                    httpServer.start();
                } catch (RuntimeException e) {
                    closeHttpServer();
                    throw e;
                }
            } else {
                httpServer.refresh(() -> ForgeRegistryExtractor.extract(source.getServer()));
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Could not start Match & Patch", e);
            source.sendFailure(Component.literal("Could not start Match & Patch. See the server log."));
            return 0;
        }

        Component link = serverLink();
        source.sendSuccess(() -> Component.literal("Open Match & Patch at ").append(link), false);
        if (!source.getServer().isSingleplayer()) {
            LOGGER.info("Match & Patch is available at {}", link.getString());
            String tunnel = httpServer.sshTunnelHint();
            LOGGER.info("{}", tunnel);
            if (source.getEntity() != null) source.sendSuccess(() -> Component.literal(tunnel), false);
        }
        return 1;
    }

    private int status(CommandSourceStack source) {
        if (httpServer == null) {
            source.sendSuccess(() -> Component.literal("Match & Patch is stopped."), false);
            return 0;
        }
        Summary summary = httpServer.summary();

        Component link = serverLink();
        String counts = ("%nScanned %d mods, %d items and %d recipes."
                + "%n%d untagged items, %d hardcoded recipe findings, %d duplicate groups, %d wood gaps."
                + "%nHealth score %d/100.").formatted(summary.modsScanned(), summary.itemsScanned(),
                summary.recipesScanned(), summary.untaggedCount(), summary.hardcodedRecipeCount(),
                summary.duplicateGroupCount(), summary.woodGapCount(), summary.healthScore());
        source.sendSuccess(() -> Component.literal("Match & Patch is running at ").append(link).append(counts), false);
        return 1;
    }

    private int stop(CommandSourceStack source) {
        if (httpServer == null) {
            source.sendSuccess(() -> Component.literal("Match & Patch is already stopped."), false);
            return 0;
        }
        closeHttpServer();
        source.sendSuccess(() -> Component.literal("Match & Patch stopped."), false);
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
        }
    }
}
