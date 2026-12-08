package dev.lasu.matchpatch.core.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JarIconExtractorTest {
    @Test
    void resolvesItemLayersAndInheritedBlockTextures(@TempDir Path temp) throws IOException {
        var itemPng = texture(0xffaabbcc);
        var blockPng = texture(0xffbb8844);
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
                    {"parent":"example:item/flat_base"}
                    """);
            write(example.resolve("models/item/flat_base.json"), """
                    {"parent":"minecraft:item/handheld","textures":{"layer0":"example:item/food/stew"},
                     "elements":[{"from":[0,0,0],"to":[16,16,16],"faces":{"up":{"texture":"#layer0"}}}]}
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

    @Test
    void rendersCubeTemplatesWithThreeShadedFaces(@TempDir Path temp) throws IOException {
        write(temp.resolve("assets/example/models/item/planks.json"), """
                {"parent":"example:block/planks","elements":[]}
                """);
        write(temp.resolve("assets/example/models/block/planks.json"), """
                {"parent":"block/cube_all","textures":{"all":"#wood","wood":"example:block/wood"}}
                """);
        write(temp.resolve("assets/example/models/item/log.json"), """
                {"parent":"block/cube_column","textures":{"side":"example:block/wood","end":"example:block/end"}}
                """);
        writeTexture(temp, "wood", 0xffc8c8c8);
        writeTexture(temp, "end", 0xff886644);
        var extractor = new JarIconExtractor(List.of(temp::resolve), getClass());

        assertCube(icon(extractor, "planks"), 0xffc8c8c8);
        assertCube(icon(extractor, "log"), 0xff886644);
    }

    @Test
    void rendersInheritedTableGeometryWithOpenSpaceBetweenLegs(@TempDir Path temp) throws IOException {
        write(temp.resolve("assets/example/models/item/table.json"), """
                {"parent":"example:block/table","textures":{"wood":"example:block/wood"}}
                """);
        String faces = """
                {"north":{"texture":"#surface"},"east":{"texture":"#surface"},"up":{"texture":"#surface"}}
                """;
        String leg = "{\"from\":[%d,0,%d],\"to\":[%d,12,%d],\"faces\":%s}";
        write(temp.resolve("assets/example/models/block/table.json"), """
                {"textures":{"surface":"#wood"},"elements":[
                  {"from":[0,12,0],"to":[16,16,16],"faces":%s},
                  %s,%s,%s,%s
                ]}
                """.formatted(faces, leg.formatted(1, 1, 4, 4, faces), leg.formatted(12, 1, 15, 4, faces),
                leg.formatted(1, 12, 4, 15, faces), leg.formatted(12, 12, 15, 15, faces)));
        writeTexture(temp, "wood", 0xffc8c8c8);
        var table = icon(new JarIconExtractor(List.of(temp::resolve), getClass()), "table");
        assertEquals(0xffc8c8c8, table.getRGB(64, 32), "tabletop");
        int gapsBetweenOpaquePixels = 0;
        int opaquePixels = 0;
        for (int y = 72; y < 112; y++) {
            boolean seenLeg = false;
            boolean seenGap = false;
            for (int x = 0; x < table.getWidth(); x++) {
                if (table.getRGB(x, y) >>> 24 == 0) {
                    if (seenLeg) seenGap = true;
                } else {
                    opaquePixels++;
                    if (seenGap) gapsBetweenOpaquePixels++;
                    seenLeg = true;
                    seenGap = false;
                }
            }
        }
        assertTrue(opaquePixels > 320, "visible legs below the tabletop");
        assertTrue(gapsBetweenOpaquePixels >= 20, "transparent space between legs");
    }

    private static BufferedImage icon(JarIconExtractor extractor, String id) throws IOException {
        byte[] png = extractor.apply("example:" + id);
        assertNotNull(png);
        var icon = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(icon);
        assertEquals(128, icon.getWidth());
        assertEquals(128, icon.getHeight());
        assertTrue(icon.getColorModel().hasAlpha());
        return icon;
    }

    private static void assertCube(BufferedImage icon, int top) {
        for (int x : new int[]{0, 127}) {
            for (int y : new int[]{0, 127}) assertEquals(0, icon.getRGB(x, y));
        }
        assertEquals(top, icon.getRGB(64, 32));
        assertEquals(0xffa0a0a0, icon.getRGB(32, 72));
        assertEquals(0xff7c7c7c, icon.getRGB(96, 72));
    }

    private static void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static void writeTexture(Path temp, String name, int color) throws IOException {
        Path path = temp.resolve("assets/example/textures/block/" + name + ".png");
        Files.createDirectories(path.getParent());
        Files.write(path, texture(color));
    }

    private static byte[] texture(int color) throws IOException {
        var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, color);
        }
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}
