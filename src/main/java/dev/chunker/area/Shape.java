package dev.chunker.area;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@FunctionalInterface
public interface Shape {

    boolean contains(double x, double z);

    default boolean usesBothRadii() {
        return false;
    }

    static Shape of(String name) {
        if (name == null) throw new IllegalArgumentException("shape");
        var result = Registry.SHAPES.get(name.toLowerCase(Locale.ROOT));
        if (result == null) throw new IllegalArgumentException(name);
        return result;
    }

    static void register(String name, Shape shape) {
        if (name == null || shape == null
            || !name.matches("[a-z][a-z0-9_-]*")
            || Registry.SHAPES.putIfAbsent(name, shape) != null)
            throw new IllegalArgumentException(String.valueOf(name));
    }

    static List<String> names() {
        return Registry.SHAPES.keySet()
            .stream()
            .sorted()
            .toList();
    }

    class Registry {

        private static final Map<String, Shape> SHAPES = new ConcurrentHashMap<>();
        static {
            Shape square = (x, z) -> Math.abs(x) <= 1 && Math.abs(z) <= 1;
            Shape circle = (x, z) -> x * x + z * z <= 1;
            register("square", square);
            register("rectangle", new Stretched(square));
            register("circle", circle);
            register("ellipse", new Stretched(circle));
            register("oval", of("ellipse"));
            register("diamond", (x, z) -> Math.abs(x) + Math.abs(z) < 1);
            register("triangle", (x, z) -> z < 1 && 2 * Math.abs(x) < z + 1);
            register("pentagon", polygon(5, -90, 1));
            register("hexagon", polygon(6, 0, 1));
            register("star", polygon(10, -90, (3 - Math.sqrt(5)) / 2));
        }

        private Registry() {}

        private static Shape polygon(int vertices, int rotation, double inner) {
            double[] xs = new double[vertices];
            double[] zs = new double[vertices];
            for (int i = 0; i < vertices; i++) {
                double angle = Math.toRadians(rotation + i * 360.0 / vertices);
                double radius = (i & 1) == 0 ? 1 : inner;
                xs[i] = Math.cos(angle) * radius;
                zs[i] = Math.sin(angle) * radius;
            }
            return (x, z) -> {
                boolean inside = false;
                for (int i = 0, j = vertices - 1; i < vertices; j = i++) {
                    if ((zs[i] > z) != (zs[j] > z) && x < (xs[j] - xs[i]) * (z - zs[i]) / (zs[j] - zs[i]) + xs[i])
                        inside = !inside;
                }
                return inside;
            };
        }

        private record Stretched(Shape base) implements Shape {

            @Override
            public boolean contains(double x, double z) {
                return base.contains(x, z);
            }

            @Override
            public boolean usesBothRadii() {
                return true;
            }
        }
    }
}
