package dev.lasu.matchpatch.core.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import static dev.lasu.matchpatch.core.server.JarIconExtractor.string;

final class BlockIconRenderer {
    private static final int SIZE = 128;
    private static final int DRAW_SIZE = SIZE - 8;
    private static final double YAW = Math.sqrt(0.5); // sin(45°) and cos(45°)
    private static final double PITCH_SIN = 0.5;
    private static final double PITCH_COS = Math.sqrt(0.75);
    private static final double CUBE_SCALE = DRAW_SIZE / (16 * (PITCH_COS + 2 * YAW * PITCH_SIN));

    private record Point(double x, double y, double z) {
        Screen project() {
            return new Screen(-(x + z) * YAW, (x - z) * YAW * PITCH_SIN - y * PITCH_COS);
        }

        double depth() {
            return (x - z) * YAW * PITCH_COS + y * PITCH_SIN;
        }
    }

    private record Screen(double x, double y) {}

    private record Uv(double u0, double v0, double u1, double v1) {}

    private record Face(Screen origin, Screen right, Screen bottom, Uv uv, int rotation,
                        double light, BufferedImage texture) {
        Screen corner() {
            return new Screen(right.x + bottom.x - origin.x, right.y + bottom.y - origin.y);
        }
    }

    private record Cuboid(double depth, List<Face> faces) {}

    // Each face is described by the vertices at the top left, top right, and bottom left of its UV rectangle.
    private enum Direction {
        UP(1), EAST(0.8), NORTH(0.62), WEST(0.8), SOUTH(0.62), DOWN(0.5);

        final double light;
        final String key = name().toLowerCase(Locale.ROOT);

        Direction(double light) {
            this.light = light;
        }

        List<Point> vertices(Point low, Point high) {
            double x0 = low.x, y0 = low.y, z0 = low.z;
            double x1 = high.x, y1 = high.y, z1 = high.z;
            return switch (this) {
                case UP -> List.of(new Point(x0, y1, z0), new Point(x1, y1, z0), new Point(x0, y1, z1));
                case DOWN -> List.of(new Point(x0, y0, z1), new Point(x1, y0, z1), new Point(x0, y0, z0));
                case EAST -> List.of(new Point(x1, y1, z1), new Point(x1, y1, z0), new Point(x1, y0, z1));
                case WEST -> List.of(new Point(x0, y1, z0), new Point(x0, y1, z1), new Point(x0, y0, z0));
                case NORTH -> List.of(new Point(x1, y1, z0), new Point(x0, y1, z0), new Point(x1, y0, z0));
                case SOUTH -> List.of(new Point(x0, y1, z1), new Point(x1, y1, z1), new Point(x0, y0, z1));
            };
        }

        Uv uv(Point low, Point high) {
            return switch (this) {
                case UP -> new Uv(low.x, low.z, high.x, high.z);
                case DOWN -> new Uv(low.x, 16 - high.z, high.x, 16 - low.z);
                case EAST -> new Uv(16 - high.z, 16 - high.y, 16 - low.z, 16 - low.y);
                case WEST -> new Uv(low.z, 16 - high.y, high.z, 16 - low.y);
                case NORTH -> new Uv(16 - high.x, 16 - high.y, 16 - low.x, 16 - low.y);
                case SOUTH -> new Uv(low.x, 16 - high.y, high.x, 16 - low.y);
            };
        }
    }

    private BlockIconRenderer() {}

    static boolean isCubeTemplate(String model) {
        return switch (model) {
            case "minecraft:block/cube_all", "minecraft:block/cube_column",
                 "minecraft:block/cube_bottom_top", "minecraft:block/orientable" -> true;
            default -> false;
        };
    }

    static byte[] render(JsonArray elements, String template, Function<String, byte[]> readTexture) {
        if (elements == null && template == null) return null;
        try {
            var textures = new HashMap<String, BufferedImage>();
            Function<String, BufferedImage> texture = id -> textures.computeIfAbsent(id,
                    key -> decode(readTexture.apply(key)));
            var cuboids = new ArrayList<Cuboid>();
            if (elements == null) {
                cuboids.add(cuboid(cube(template), texture));
            } else {
                for (var element : elements) cuboids.add(cuboid(element.getAsJsonObject(), texture));
            }
            cuboids.sort(Comparator.comparingDouble(Cuboid::depth));
            var bounds = new Bounds();
            for (var cuboid : cuboids) {
                for (var face : cuboid.faces) {
                    bounds.include(face.origin);
                    bounds.include(face.right);
                    bounds.include(face.bottom);
                    bounds.include(face.corner());
                }
            }
            if (!Double.isFinite(bounds.minX)) return null;

            double scale = Math.min(CUBE_SCALE, DRAW_SIZE / Math.max(bounds.maxX - bounds.minX, bounds.maxY - bounds.minY));
            double offsetX = (SIZE - (bounds.minX + bounds.maxX) * scale) / 2;
            double offsetY = (SIZE - (bounds.minY + bounds.maxY) * scale) / 2;
            var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
            boolean painted = false;
            for (var cuboid : cuboids) {
                for (var face : cuboid.faces) painted |= paint(image, face, scale, offsetX, offsetY);
            }
            if (!painted) return null;

            var bytes = new ByteArrayOutputStream();
            return ImageIO.write(image, "png", bytes) ? bytes.toByteArray() : null;
        } catch (IOException | IllegalArgumentException | IllegalStateException | ClassCastException |
                 UnsupportedOperationException | IndexOutOfBoundsException ignored) {
            return null;
        }
    }

    private static JsonObject cube(String template) {
        var cube = new JsonObject();
        cube.add("from", coordinates(0));
        cube.add("to", coordinates(16));
        var faces = new JsonObject();
        for (var direction : Direction.values()) {
            String key = switch (template) {
                case "minecraft:block/cube_all" -> "all";
                case "minecraft:block/cube_column" -> switch (direction) {
                    case UP, DOWN -> "end";
                    default -> "side";
                };
                case "minecraft:block/cube_bottom_top" -> switch (direction) {
                    case UP -> "top";
                    case DOWN -> "bottom";
                    default -> "side";
                };
                default -> switch (direction) {
                    case UP, DOWN -> "top";
                    case NORTH -> "front";
                    default -> "side";
                };
            };
            var face = new JsonObject();
            face.addProperty("texture", "#" + key);
            faces.add(direction.key, face);
        }
        cube.add("faces", faces);
        return cube;
    }

    private static JsonArray coordinates(int value) {
        var coordinates = new JsonArray();
        for (int axis = 0; axis < 3; axis++) coordinates.add(value);
        return coordinates;
    }

    private static Cuboid cuboid(JsonObject element, Function<String, BufferedImage> texture) {
        Point low = point(element.getAsJsonArray("from"));
        Point high = point(element.getAsJsonArray("to"));
        var definitions = element.getAsJsonObject("faces");
        if (definitions == null) throw new IllegalArgumentException("Missing element faces");
        var transform = elementTransform(element.getAsJsonObject("rotation"));
        var faces = new ArrayList<Face>();
        for (var direction : Direction.values()) {
            var face = definitions.getAsJsonObject(direction.key);
            if (face == null) continue;
            var vertices = direction.vertices(low, high);
            var origin = transform.apply(vertices.get(0)).project();
            var right = transform.apply(vertices.get(1)).project();
            var bottom = transform.apply(vertices.get(2)).project();
            // The UV vertices wind clockwise on the screen for front-facing surfaces.
            if (determinant(origin, right, bottom) <= 1e-8) continue;

            var image = texture.apply(string(face.get("texture")));
            if (image == null) throw new IllegalArgumentException("Missing face texture");
            var uv = direction.uv(low, high);
            var explicit = face.getAsJsonArray("uv");
            if (explicit != null) uv = new Uv(number(explicit, 0), number(explicit, 1),
                    number(explicit, 2), number(explicit, 3));
            int rotation = face.has("rotation") ? face.get("rotation").getAsInt() : 0;
            faces.add(new Face(origin, right, bottom, uv, rotation, direction.light, image));
        }
        Point center = new Point((low.x + high.x) / 2, (low.y + high.y) / 2, (low.z + high.z) / 2);
        return new Cuboid(transform.apply(center).depth(), faces);
    }

    private static Point point(JsonArray values) {
        if (values == null) throw new IllegalArgumentException("Missing model coordinates");
        return new Point(number(values, 0), number(values, 1), number(values, 2));
    }

    private static double number(JsonArray values, int index) {
        double value = values.get(index).getAsDouble();
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Invalid model coordinate");
        return value;
    }

    private static UnaryOperator<Point> elementTransform(JsonObject rotation) {
        if (rotation == null || !rotation.has("angle")) return UnaryOperator.identity();
        double angle = Math.toRadians(rotation.get("angle").getAsDouble());
        if (angle == 0) return UnaryOperator.identity();
        Point pivot = point(rotation.getAsJsonArray("origin"));
        double sin = Math.sin(angle), cos = Math.cos(angle);
        double scale = rotation.has("rescale") && rotation.get("rescale").getAsBoolean() ? 1 / cos : 1;
        String axis = string(rotation.get("axis"));
        return point -> {
            double x = point.x - pivot.x, y = point.y - pivot.y, z = point.z - pivot.z;
            return switch (axis) {
                case "x" -> new Point(point.x, pivot.y + scale * (y * cos - z * sin), pivot.z + scale * (y * sin + z * cos));
                case "y" -> new Point(pivot.x + scale * (x * cos + z * sin), point.y, pivot.z + scale * (z * cos - x * sin));
                case "z" -> new Point(pivot.x + scale * (x * cos - y * sin), pivot.y + scale * (x * sin + y * cos), point.z);
                default -> throw new IllegalArgumentException("Invalid element rotation axis");
            };
        };
    }

    private static BufferedImage decode(byte[] bytes) {
        if (bytes == null) return null;
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                // Bound the decoded allocation independently of the compressed JAR-entry size.
                if ((long) reader.getWidth(0) * reader.getHeight(0) > 1024 * 1024) return null;
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException ignored) {
            return null;
        }
    }

    private static double determinant(Screen origin, Screen right, Screen bottom) {
        return (right.x - origin.x) * (bottom.y - origin.y) - (right.y - origin.y) * (bottom.x - origin.x);
    }

    private static boolean paint(BufferedImage image, Face face, double scale, double offsetX, double offsetY) {
        var bounds = new Bounds();
        bounds.include(face.origin);
        bounds.include(face.right);
        bounds.include(face.bottom);
        bounds.include(face.corner());
        int minX = Math.max(0, (int) Math.floor(bounds.minX * scale + offsetX));
        int minY = Math.max(0, (int) Math.floor(bounds.minY * scale + offsetY));
        int maxX = Math.min(SIZE, (int) Math.ceil(bounds.maxX * scale + offsetX));
        int maxY = Math.min(SIZE, (int) Math.ceil(bounds.maxY * scale + offsetY));
        double det = determinant(face.origin, face.right, face.bottom);
        boolean painted = false;
        for (int y = minY; y < maxY; y++) {
            for (int x = minX; x < maxX; x++) {
                // Invert the projected UV basis at the center of the output pixel.
                var pixel = new Screen((x + 0.5 - offsetX) / scale, (y + 0.5 - offsetY) / scale);
                double u = determinant(face.origin, pixel, face.bottom) / det;
                double v = determinant(face.origin, face.right, pixel) / det;
                if (u < -1e-8 || u > 1 + 1e-8 || v < -1e-8 || v > 1 + 1e-8) continue;
                int color = sample(face, u, v);
                if (color >>> 24 == 0) continue;
                image.setRGB(x, y, blend(color, image.getRGB(x, y), face.light));
                painted = true;
            }
        }
        return painted;
    }

    private static int sample(Face face, double u, double v) {
        double s = switch (face.rotation) {
            case 90 -> v;
            case 180 -> 1 - u;
            case 270 -> 1 - v;
            default -> u;
        };
        double t = switch (face.rotation) {
            case 90 -> 1 - u;
            case 180 -> 1 - v;
            case 270 -> u;
            default -> v;
        };
        var texture = face.texture;
        int x = texel(face.uv.u0, face.uv.u1, s, texture.getWidth());
        int y = texel(face.uv.v0, face.uv.v1, t, texture.getHeight());
        return texture.getRGB(x, y);
    }

    private static int texel(double start, double end, double position, int size) {
        int pixel = (int) Math.floor((start + position * (end - start)) * size / 16);
        return Math.max(0, Math.min(size - 1, pixel));
    }

    private static int blend(int source, int destination, double light) {
        int alpha = source >>> 24;
        int background = ((destination >>> 24) * (255 - alpha) + 127) / 255;
        int total = alpha + background;
        int color = total << 24;
        for (int shift = 0; shift < 24; shift += 8) {
            int channel = (int) Math.round((source >> shift & 255) * light);
            color |= ((channel * alpha + (destination >> shift & 255) * background + total / 2) / total) << shift;
        }
        return color;
    }

    private static final class Bounds {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;

        void include(Screen point) {
            minX = Math.min(minX, point.x);
            minY = Math.min(minY, point.y);
            maxX = Math.max(maxX, point.x);
            maxY = Math.max(maxY, point.y);
        }
    }
}
