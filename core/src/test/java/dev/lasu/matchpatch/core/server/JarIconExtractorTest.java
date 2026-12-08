package dev.lasu.matchpatch.core.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class JarIconExtractorTest {
    @Test
    void resolvesItemLayersAndInheritedBlockTextures(@TempDir Path temp) throws IOException {
        var itemPng = pixel(0xffaabbcc);
        var blockPng = pixel(0xffbb8844);
        try (var vanilla = FileSystems.newFileSystem(URI.create("jar:" + temp.resolve("vanilla.jar").toUri()),
                Map.of("create", "true"));
             var mod = FileSystems.newFileSystem(URI.create("jar:" + temp.resolve("mod.jar").toUri()),
                     Map.of("create", "true"))) {
            var minecraft = vanilla.getPath("/assets/minecraft");
            var example = mod.getPath("/assets/example");
            write(minecraft.resolve("models/item/cod.json"), """
                    {"parent":"item/generated","textures":{"layer0":"item/fish/cod"}}
                    """);
            write(example.resolve("models/item/stew.json"), """
                    {"parent":"minecraft:item/generated","textures":{"layer0":"example:item/food/stew"}}
                    """);
            write(minecraft.resolve("models/item/oak_planks.json"), """
                    {"parent":"minecraft:block/oak_planks"}
                    """);
            write(minecraft.resolve("models/block/oak_planks.json"), """
                    {"textures":{"all":"minecraft:block/planks/oak"}}
                    """);
            write(example.resolve("models/block/base.json"), """
                    {"textures":{"wood":"minecraft:block/planks/oak"}}
                    """);
            Files.createDirectories(minecraft.resolve("textures/item/fish"));
            Files.createDirectories(minecraft.resolve("textures/block/planks"));
            Files.createDirectories(example.resolve("textures/item/food"));
            Files.write(minecraft.resolve("textures/item/fish/cod.png"), itemPng);
            Files.write(minecraft.resolve("textures/block/planks/oak.png"), blockPng);
            Files.write(example.resolve("textures/item/food/stew.png"), itemPng);

            var extractor = new JarIconExtractor(List.of(mod.getPath("/")::resolve, vanilla.getPath("/")::resolve),
                    getClass());
            assertArrayEquals(itemPng, extractor.apply("minecraft:cod"));
            assertArrayEquals(itemPng, extractor.apply("example:stew"));
            assertArrayEquals(blockPng, extractor.apply("minecraft:oak_planks"));

            for (String layer : List.of("all", "particle", "planks", "side", "seat")) {
                write(example.resolve("models/item/" + layer + ".json"),
                        """
                        {"parent":"example:block/%s"}
                        """.formatted(layer));
                write(example.resolve("models/block/" + layer + ".json"),
                        """
                        {"parent":"example:block/base","textures":{"%s":"#wood"}}
                        """.formatted(layer));
                assertArrayEquals(blockPng, extractor.apply("example:" + layer), layer);
            }
        }
    }

    private static void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static byte[] pixel(int color) throws IOException {
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, color);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}
