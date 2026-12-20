package dev.chunker.area;

import java.io.IOException;
import java.util.List;
import java.util.function.LongFunction;
import java.util.regex.Pattern;

import dev.chunker.area.Selection.Footprint;

/**
 * Random-access implementation of Chunky's chunk traversal orders. Checkpoints only store the next
 * index, so resuming a large selection does not require replaying earlier positions or keeping the
 * entire area in memory.
 */
public interface Traversal extends AutoCloseable {

    List<String> PATTERNS = List.of("ring", "spiral", "concentric", "strip", "loop", "region", "world", "csv");
    Pattern CSV = Pattern.compile("csv:[a-zA-Z0-9_-]{1,96}");

    long size();

    ChunkPos at(long index) throws IOException;

    @Override
    default void close() throws IOException {}

    static boolean validPattern(String name) {
        return name != null && (CSV.matcher(name)
            .matches() || !"csv".equals(name) && PATTERNS.contains(name));
    }

    static boolean fileBased(String name) {
        return name.startsWith("csv:") || "world".equals(name);
    }

    static Traversal of(Selection selection) {
        Footprint area = selection.footprint();
        String order = selection.pattern();
        if (fileBased(order)) throw new IllegalArgumentException(order);
        if (area.shape()
            .usesBothRadii() && !"loop".equals(order)
            && !"region".equals(order)) order = "strip";
        int x0 = area.x() - area.rx();
        int z0 = area.z() - area.rz();
        int width = 2 * area.rx() + 1;
        int height = 2 * area.rz() + 1;
        LongFunction<ChunkPos> lookup = switch (order) {
            case "loop" -> n -> new ChunkPos(x0 + (int) (n / height), z0 + (int) (n % height));
            case "strip" -> n -> {
                long stripSize = 64L * height;
                int left = (int) (n / stripSize) * 64;
                long offset = n % stripSize;
                int stride = Math.min(64, width - left);
                return new ChunkPos(x0 + left + (int) (offset % stride), z0 + (int) (offset / stride));
            };
            case "region" -> n -> region(x0, z0, width, height, n);
            case "ring" -> n -> ring(area, n);
            case "concentric" -> n -> spiral(area.x(), area.z(), n, true);
            case "spiral" -> n -> spiral(area.x(), area.z(), n, false);
            default -> throw new IllegalArgumentException(order);
        };
        return new Indexed(area.size(), lookup);
    }

    static ChunkPos spiral(int x, int z, long index, boolean concentric) {
        if (index == 0) return new ChunkPos(x, z);
        int radius = ((int) Math.sqrt(index) + 1) / 2;
        int side = 2 * radius;
        int edge = (int) (index - (side - 1L) * (side - 1L));
        if (concentric && (radius & 1) == 0) edge = 4 * side - 1 - edge;
        int step = edge % side;
        return switch (edge / side) {
            case 0 -> new ChunkPos(x + radius, z + radius - 1 - step);
            case 1 -> new ChunkPos(x + radius - 1 - step, z - radius);
            case 2 -> new ChunkPos(x - radius, z - radius + 1 + step);
            default -> new ChunkPos(x - radius + 1 + step, z + radius);
        };
    }

    // Traverses outward in 64-chunk-wide bands so chunk population stays near recently generated chunks.
    private static ChunkPos ring(Footprint area, long index) {
        int completed = ((int) Math.sqrt(index) - 1) / 2;
        if (completed < 31) {
            int radius = Math.min(31, area.rx());
            int side = 2 * radius + 1;
            return new ChunkPos(area.x() - radius + (int) (index % side), area.z() - radius + (int) (index / side));
        }
        int inner = 31 + (completed - 31) / 64 * 64;
        int outer = Math.min(inner + 64, area.rx());
        int width = outer - inner;
        long side = 2L * outer + 1;
        long previous = (2L * inner + 1) * (2L * inner + 1);
        long step = index - previous;
        long half = (side * side - previous) / 2;
        int sign = step >= half ? -1 : 1;
        step %= half;
        if (step < side * width) {
            return new ChunkPos(
                area.x() + sign * ((int) (step / width) - outer),
                area.z() - sign * (inner + 1 + (int) (step % width)));
        }
        step -= side * width;
        return new ChunkPos(
            area.x() + sign * (inner + 1 + (int) (step % width)),
            area.z() + sign * ((int) (step / width) - inner));
    }

    // Clips partial regions along the selection edges and traverses full interior regions in Hilbert order.
    private static ChunkPos region(int x0, int z0, int width, int height, long n) {
        int top = Math.max(z0, (z0 + (int) (n / width)) & ~31);
        int rows = Math.min(z0 + height - top, 32 - (top & 31));
        long offset = n - (long) (top - z0) * width;
        int left = Math.max(x0, (x0 + (int) (offset / rows)) & ~31);
        int columns = Math.min(x0 + width - left, 32 - (left & 31));
        int d = (int) (offset - (long) (left - x0) * rows);
        if (columns != 32 || rows != 32) return new ChunkPos(left + d % columns, top + d / columns);
        int x = 0, z = 0;
        for (int scale = 1; scale < 32; scale *= 2) {
            int dx = (d >>> 1) & 1;
            int dz = (d ^ dx) & 1;
            if (dz == 0) {
                int oldX = x;
                x = dx == 1 ? scale - 1 - z : z;
                z = dx == 1 ? scale - 1 - oldX : oldX;
            }
            x += scale * dx;
            z += scale * dz;
            d >>>= 2;
        }
        return new ChunkPos(left + x, top + z);
    }

    record Indexed(long size, LongFunction<ChunkPos> lookup) implements Traversal {

        @Override
        public ChunkPos at(long index) {
            if (index < 0 || index >= size) throw new IndexOutOfBoundsException(Long.toString(index));
            return lookup.apply(index);
        }
    }
}
