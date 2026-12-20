package dev.chunker.area;

import java.util.Locale;

public record Selection(int dimension, String shape, double centerX, double centerZ, double radiusX, double radiusZ,
    String pattern, int limit) {

    public static final int WORLD_LIMIT = 30_000_000;

    public Selection {
        if (shape == null) throw new IllegalArgumentException("shape");
        shape = shape.toLowerCase(Locale.ROOT);
        Shape.of(shape);
        if (!Double.isFinite(centerX) || !Double.isFinite(centerZ)
            || centerX < -WORLD_LIMIT
            || centerX >= WORLD_LIMIT
            || centerZ < -WORLD_LIMIT
            || centerZ >= WORLD_LIMIT) throw new IllegalArgumentException("center");
        if (!(radiusX >= 0 && radiusX <= WORLD_LIMIT && radiusZ >= 0 && radiusZ <= WORLD_LIMIT))
            throw new IllegalArgumentException("radius");
        if (limit < 0) throw new IllegalArgumentException("limit");
        if (!Traversal.validPattern(pattern)) throw new IllegalArgumentException("pattern");
    }

    public static Selection defaults(int dimension) {
        return new Selection(dimension, "square", 0, 0, 500, 500, "ring", 0);
    }

    public Selection world(int value) {
        return new Selection(value, shape, centerX, centerZ, radiusX, radiusZ, pattern, limit);
    }

    public Selection center(double x, double z) {
        return new Selection(dimension, shape, x, z, radiusX, radiusZ, pattern, limit);
    }

    public Selection radius(double x, double z) {
        return new Selection(dimension, shape, centerX, centerZ, x, z, pattern, limit);
    }

    /**
     * Updates both radii and switches between square/rectangle or circle/ellipse when the values
     * differ, matching Chunky's radius editor without altering saved selection geometry.
     */
    public Selection withRadii(double x, double z) {
        String adjusted = switch (shape) {
            case "square", "rectangle" -> x == z ? "square" : "rectangle";
            case "circle", "ellipse", "oval" -> x == z ? "circle" : "ellipse";
            default -> shape;
        };
        return new Selection(dimension, adjusted, centerX, centerZ, x, z, pattern, limit);
    }

    public Selection shape(String value) {
        return new Selection(dimension, value, centerX, centerZ, radiusX, radiusZ, pattern, limit);
    }

    public Selection pattern(String value) {
        return new Selection(dimension, shape, centerX, centerZ, radiusX, radiusZ, value, limit);
    }

    public Selection limit(int value) {
        return new Selection(dimension, shape, centerX, centerZ, radiusX, radiusZ, pattern, value);
    }

    public Footprint footprint() {
        Shape geometry = Shape.of(shape);
        int rx = (int) Math.ceil(radiusX / 16);
        int rz = geometry.usesBothRadii() ? (int) Math.ceil(radiusZ / 16) : rx;
        return new Footprint(geometry, (int) Math.floor(centerX / 16), (int) Math.floor(centerZ / 16), rx, rz);
    }

    public record Footprint(Shape shape, int x, int z, int rx, int rz) {

        public boolean contains(int chunkX, int chunkZ) {
            return shape.contains((chunkX - x) / (rx + 0.5), (chunkZ - z) / (rz + 0.5));
        }

        public long size() {
            return (2L * rx + 1) * (2L * rz + 1);
        }
    }
}
