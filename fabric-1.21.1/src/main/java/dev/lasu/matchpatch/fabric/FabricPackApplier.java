package dev.lasu.matchpatch.fabric;

import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.server.PersistentPackApplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

final class FabricPackApplier {
    private FabricPackApplier() {}

    static PersistentPackApplier create(MinecraftServer server, RegistrySnapshot snapshot) throws IOException {
        return new PersistentPackApplier(FabricLoader.getInstance().getGameDir(), server.getWorldPath(LevelResource.DATAPACK_DIR),
                snapshot, pack -> reloadAndScan(server, pack));
    }

    private static RegistrySnapshot reloadAndScan(MinecraftServer server, Path pack) {
        if (!server.isRunning()) {
            throw new IllegalStateException("Minecraft is stopping");
        }
        try {
            // Only the worker calls the core applier. Server callbacks access Minecraft state alone.
            return server.submit(() -> reload(server, pack)).thenCompose(reload -> reload)
                    .thenCompose(ignored -> server.submit(() -> FabricRegistryScanner.extract(server)))
                    .join();
        } catch (CompletionException e) {
            throw new IllegalStateException("Minecraft reload or registry scan failed: " + e.getCause().getMessage(), e);
        }
    }

    private static CompletableFuture<Void> reload(MinecraftServer server, Path pack) {
        if (!server.isRunning()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Minecraft is stopping"));
        }
        var repository = server.getPackRepository();
        repository.reload();
        var selected = new LinkedHashSet<>(repository.getSelectedIds());
        var available = repository.getAvailableIds();
        selected.retainAll(available);
        if (pack != null && pack.equals(server.getWorldPath(LevelResource.DATAPACK_DIR)
                .toAbsolutePath().normalize().resolve(PersistentPackApplier.PACK_NAME))) {
            String id = "file/" + PersistentPackApplier.PACK_NAME;
            if (!available.contains(id)) {
                throw new IllegalStateException("Minecraft did not discover datapack " + pack);
            }
            selected.remove(id);
            selected.add(id);
        } else if (pack != null) {
            String name = pack.getFileName().toString();
            var matches = available.stream()
                    .filter(id -> id.equals(name) || id.endsWith("/" + name) || id.endsWith(":" + name))
                    .toList();
            String folder = pack.getParent().getFileName().toString();
            String expected = switch (folder) {
                case "datapacks" -> name; // Paxi
                case "data", "packs" -> available.contains("openloader/" + pack)
                        ? "openloader/" + pack : "data/" + name;
                default -> null;
            };
            if (expected != null && available.contains(expected)) {
                matches = java.util.List.of(expected);
            }
            if (matches.size() != 1) {
                throw new IllegalStateException("Minecraft could not identify the global datapack in " + pack
                        + ". Check that its global datapack loader is installed and configured for that folder.");
            }
            selected.remove(matches.get(0));
            selected.add(matches.get(0));
        }
        return server.reloadResources(selected);
    }
}
