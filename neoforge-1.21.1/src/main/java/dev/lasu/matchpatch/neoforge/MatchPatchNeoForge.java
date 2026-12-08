package dev.lasu.matchpatch.neoforge;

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
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Function;

@Mod("matchpatch")
public final class MatchPatchNeoForge {
    private static final Logger LOGGER = LogUtils.getLogger();

    private ActiveServer active;

    public MatchPatchNeoForge() {
        NeoForge.EVENT_BUS.addListener(this::registerCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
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
            MinecraftServer minecraft = source.getServer();
            if (active == null) {
                RegistrySnapshot snapshot = NeoForgeRegistryExtractor.extract(minecraft);
                CompatHttpServer http = new CompatHttpServer(snapshot, NeoForgePackApplier.create(minecraft, snapshot),
                        new JarIconExtractor(ModList.get().getModFiles().stream()
                                .<Function<String, Path>>map(file -> file.getFile()::findResource)
                                .toList(), MinecraftServer.class));
                try {
                    http.start();
                } catch (RuntimeException e) {
                    http.close();
                    throw e;
                }
                active = new ActiveServer(http);
            } else {
                active.http().refresh(() -> NeoForgeRegistryExtractor.extract(minecraft));
            }
            String url = active.url();
            source.sendSuccess(() -> Component.literal("Match & Patch is available at ").append(link(url)), false);
            if (!minecraft.isSingleplayer()) {
                LOGGER.info("Match & Patch is available at {}", url);
                String tunnel = active.http().sshTunnelHint();
                LOGGER.info("{}", tunnel);
                if (source.getEntity() != null) source.sendSuccess(() -> Component.literal(tunnel), false);
            }
            return 1;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Could not open Match & Patch", e);
            source.sendFailure(Component.literal("Could not open Match & Patch. See the server log for details."));
            return 0;
        }
    }

    private int status(CommandSourceStack source) {
        ActiveServer current = active;
        if (current == null) {
            source.sendSuccess(() -> Component.literal("Match & Patch is stopped."), false);
            return 0;
        }

        Summary summary = current.http().summary();
        source.sendSuccess(() -> Component.literal("Match & Patch is running at ").append(link(current.url()))
                .append(Component.literal(
                        "\nScanned %d mods, %d items, and %d recipes."
                                .formatted(summary.modsScanned(), summary.itemsScanned(), summary.recipesScanned())))
                .append(Component.literal(
                        "\n%d untagged items, %d hardcoded recipe findings, %d duplicate groups, %d wood gaps. "
                                .formatted(summary.untaggedCount(), summary.hardcodedRecipeCount(),
                                        summary.duplicateGroupCount(), summary.woodGapCount())))
                .append(Component.literal("Health score %d/100.".formatted(summary.healthScore()))), false);
        return 1;
    }

    private int stop(CommandSourceStack source) {
        boolean wasRunning = active != null;
        closeServer();
        source.sendSuccess(() -> Component.literal(wasRunning
                ? "Match & Patch stopped."
                : "Match & Patch is already stopped."), false);
        return wasRunning ? 1 : 0;
    }

    private void onServerStopping(ServerStoppingEvent event) {
        closeServer();
    }

    private void closeServer() {
        if (active != null) {
            active.http().close();
            active = null;
        }
    }

    private static Component link(String url) {
        return Component.literal(url).withStyle(style -> style
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url)));
    }

    private record ActiveServer(CompatHttpServer http) {
        private String url() {
            return "http://127.0.0.1:" + http.getPort() + "/";
        }
    }
}
