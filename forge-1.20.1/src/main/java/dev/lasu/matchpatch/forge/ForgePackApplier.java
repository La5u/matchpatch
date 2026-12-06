package dev.lasu.matchpatch.forge;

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
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;

public final class ForgePackApplier implements PackApplier {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String DEFAULT_PACK_NAME = "matchpatch_generated";
    private static final Pattern PACK_NAME = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9_.-]*");

    private final MinecraftServer server;
    private final RegistrySnapshot snapshot;

    public ForgePackApplier(MinecraftServer server, RegistrySnapshot snapshot) {
        this.server = server;
        this.snapshot = snapshot;
    }

    @Override
    public ApplyResult apply(String format, PatchPlan plan) {
        if (!snapshot.mcVersion().equals(plan.mcVersion())) {
            throw new IllegalArgumentException("The patch plan targets a different Minecraft version");
        }

        String packId = null;
        List<String> writtenFiles;
        try {
            switch (format) {
                case "datapack" -> {
                    String packName = plan.packName() == null ? DEFAULT_PACK_NAME : plan.packName();
                    if (!PACK_NAME.matcher(packName).matches()) {
                        throw new IllegalArgumentException("Invalid datapack name: " + packName);
                    }
                    Path pack = server.getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
                    if (Files.isSymbolicLink(pack)) {
                        throw new IOException("Datapack directory is a symbolic link: " + pack);
                    }
                    writtenFiles = writeFiles(pack, DatapackExporter.export(snapshot, plan));
                    packId = "file/" + packName;
                }
                case "kubejs" -> writtenFiles = writeFiles(FMLPaths.GAMEDIR.get(),
                        Map.of(KubeJSExporter.FILENAME, KubeJSExporter.export(plan)));
                default -> throw new IllegalArgumentException("Unsupported patch format: " + format);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write Match & Patch patch files", e);
        }

        return new ApplyResult(true, writtenFiles, reloadAndWait(packId));
    }

    private static List<String> writeFiles(Path directory, Map<String, String> files) throws IOException {
        DatapackExporter.writeToDirectory(directory, files);
        Path root = directory.toRealPath();
        return files.keySet().stream().map(root::resolve).map(Path::toString).toList();
    }

    private boolean reloadAndWait(String packId) {
        CompletableFuture<CompletableFuture<Void>> request = CompletableFuture.supplyAsync(
                () -> reload(packId), server);
        CompletableFuture<Void> completion = request.thenCompose(future -> future);
        if (server.isSameThread()) {
            server.managedBlock(completion::isDone);
        }

        try {
            completion.get();
            return true;
        } catch (InterruptedException e) {
            request.cancel(false);
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOGGER.error("Could not reload resources after writing Match & Patch patch files", e.getCause());
        }
        return false;
    }

    private CompletableFuture<Void> reload(String packId) {
        if (!server.isRunning()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Minecraft is stopping"));
        }

        PackRepository packs = server.getPackRepository();
        packs.reload();
        Set<String> selected = new LinkedHashSet<>(packs.getSelectedIds());
        if (packId != null) {
            if (!packs.isAvailable(packId)) {
                return CompletableFuture.failedFuture(new IllegalStateException("Cannot find datapack " + packId));
            }
            selected.remove(packId);
            selected.add(packId);
        }
        return server.reloadResources(selected);
    }
}
