package dev.lasu.matchpatch.neoforge;

import com.mojang.logging.LogUtils;
import dev.lasu.matchpatch.core.export.DatapackExporter;
import dev.lasu.matchpatch.core.export.KubeJSExporter;
import dev.lasu.matchpatch.core.export.PatchPlan;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.server.ApplyResult;
import dev.lasu.matchpatch.core.server.PackApplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

public final class NeoForgePackApplier implements PackApplier {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String DEFAULT_PACK_NAME = "matchpatch_generated";

    private final MinecraftServer server;
    private final RegistrySnapshot snapshot;

    public NeoForgePackApplier(MinecraftServer server, RegistrySnapshot snapshot) {
        this.server = server;
        this.snapshot = snapshot;
    }

    @Override
    public ApplyResult apply(String format, PatchPlan plan) {
        Path root;
        Map<String, String> files;
        String packId = null;
        switch (format) {
            case "datapack" -> {
                String packName = packName(plan);
                root = server.getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
                if (Files.isSymbolicLink(root)) {
                    throw new IllegalArgumentException("The generated datapack directory is a symbolic link");
                }
                files = DatapackExporter.export(snapshot, plan);
                packId = "file/" + packName;
            }
            case "kubejs" -> {
                root = FMLPaths.GAMEDIR.get();
                files = Map.of(KubeJSExporter.FILENAME, KubeJSExporter.export(plan));
            }
            default -> throw new IllegalArgumentException("Expected format datapack or kubejs");
        }

        List<String> writtenFiles = new ArrayList<>();
        try {
            Path directory = Files.createDirectories(root).toRealPath();
            for (var entry : files.entrySet()) {
                DatapackExporter.writeToDirectory(directory, Map.of(entry.getKey(), entry.getValue()));
                writtenFiles.add(directory.resolve(entry.getKey()).toString());
            }
        } catch (IOException e) {
            LOGGER.error("Failed to write Match & Patch {} files", format, e);
            return new ApplyResult(false, writtenFiles, false);
        }

        String generatedPackId = packId;
        try {
            server.submit(() -> reload(generatedPackId))
                    .thenCompose(reload -> reload)
                    .get();
            return new ApplyResult(true, writtenFiles, true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOGGER.error("Failed to reload Minecraft after applying Match & Patch {}", format, e.getCause());
        }
        return new ApplyResult(false, writtenFiles, false);
    }

    private CompletableFuture<Void> reload(String packId) {
        PackRepository packs = server.getPackRepository();
        packs.reload();
        Set<String> selected = new LinkedHashSet<>(packs.getSelectedIds());
        if (packId != null) {
            if (!packs.isAvailable(packId)) {
                throw new IllegalStateException("Minecraft did not discover datapack " + packId);
            }
            selected.add(packId);
        }
        return server.reloadResources(selected);
    }

    private static String packName(PatchPlan plan) {
        String name = plan.packName();
        if (name == null || name.isBlank()) {
            return DEFAULT_PACK_NAME;
        }
        if (name.equals(".") || name.equals("..") || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || Path.of(name).isAbsolute()) {
            throw new IllegalArgumentException("The datapack name must be a single directory name");
        }
        return name;
    }
}
