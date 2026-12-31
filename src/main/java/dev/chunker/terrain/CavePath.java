package dev.chunker.terrain;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.util.MathHelper;

/**
 * One origin's ordered tunnel slices. A worker computes only geometry. Water, biome, top and
 * filler decisions use the actual target at the time the original tunnel would have run.
 */
public class CavePath {

    public interface Carver {

        boolean chunker$ocean(Block[] blocks, int index, int x, int y, int z, int chunkX, int chunkZ);

        boolean chunker$dig(Block[] blocks, int index, int x, int y, int z, int chunkX, int chunkZ, boolean top);
    }

    // A separate cursor for each invocation allows nested generators to restore their caller.
    public static class Cursor {

        private CavePath path;
        private int next;

        public void select(CavePath origin) {
            path = origin;
            next = 0;
        }

        public boolean carve(Carver carver, long seed, int x, int z, Block[] blocks) {
            if (path == null) return false;
            if (next >= path.count || path.seeds[next] != seed || x != path.chunkX || z != path.chunkZ) {
                path = null;
                return false;
            }
            path.apply(carver, next++, x, z, blocks);
            return true;
        }
    }

    // Limit speculative memory on unusual cave systems. A discarded origin runs entirely natively.
    private static final int LIMIT = 16384;
    private final int chunkX, chunkZ;
    private final long[] seeds = new long[56];
    private final int[] starts = new int[57];
    private int[] data = new int[128];
    private int count, size;
    private int expected = -1;
    private boolean invalid;

    public CavePath(int chunkX, int chunkZ) {
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
    }

    public void reset() {
        count = size = 0;
        expected = -1;
        invalid = false;
    }

    public void begin(long seed) {
        if (count == seeds.length) {
            invalid = true;
            return;
        }
        seeds[count++] = seed;
        starts[count] = size;
    }

    public boolean valid() {
        return !invalid && expected == -1 && count > 0;
    }

    // The original probe must reach the same first ocean check for every nonempty slice.
    public void confirm(int index) {
        if (index != expected) invalid = true;
        expected = -1;
    }

    // The native tunnel controls branching, drift, trigonometry and random draws. Replay only
    // the ellipsoid rasterization here, preserving the original double evaluation order.
    public void slice(double cx, double cy, double cz, float width, int step, int length, double scale) {
        if (invalid) return;
        if (expected != -1) {
            invalid = true;
            return;
        }
        double radius = 1.5D + MathHelper.sin((float) step * (float) Math.PI / length) * width;
        double vertical = radius * scale;
        int x0 = Math.max(0, MathHelper.floor_double(cx - radius) - chunkX * 16 - 1);
        int x1 = Math.min(16, MathHelper.floor_double(cx + radius) - chunkX * 16 + 1);
        int z0 = Math.max(0, MathHelper.floor_double(cz - radius) - chunkZ * 16 - 1);
        int z1 = Math.min(16, MathHelper.floor_double(cz + radius) - chunkZ * 16 + 1);
        int y0 = Math.max(1, MathHelper.floor_double(cy - vertical) - 1);
        int y1 = Math.min(248, MathHelper.floor_double(cy + vertical) + 1);
        if (x0 >= x1 || z0 >= z1 || y1 + 1 < y0 - 1) return;
        expected = (x0 * 16 + z0) * 256 + y1 + 1;
        // A clipped ellipsoid may probe water even when its vertical dig range is empty.
        // Store the actual scan endpoints, which can both be zero at the bottom edge.
        int capacity = size + 2 + (x1 - x0) * (z1 - z0);
        if (capacity > LIMIT) {
            invalid = true;
            return;
        }
        if (capacity > data.length) data = Arrays.copyOf(data, Math.min(LIMIT, Math.max(capacity, data.length * 2)));
        int header = size;
        size += 2;
        for (int x = x0; x < x1; x++) {
            double dx = (x + chunkX * 16 + 0.5D - cx) / radius;
            for (int z = z0; z < z1; z++) {
                double dz = (z + chunkZ * 16 + 0.5D - cz) / radius;
                if (dx * dx + dz * dz >= 1D) continue;
                int high = -1, low = -1;
                for (int y = y1 - 1; y >= y0; y--) {
                    double dy = (y + 0.5D - cy) / vertical;
                    if (dy > -0.7D && dx * dx + dy * dy + dz * dz < 1D) {
                        if (high == -1) high = y;
                        low = y;
                    }
                }
                if (high >= 0) data[size++] = x << 20 | z << 16 | high << 8 | low;
            }
        }
        data[header] = size;
        data[header + 1] = x0 | (x1 - 1) << 4 | z0 << 8 | (z1 - 1) << 12 | (y0 - 1) << 16 | (y1 + 1) << 24;
        starts[count] = size;
    }

    private void apply(Carver carver, int tunnel, int chunkX, int chunkZ, Block[] blocks) {
        for (int i = starts[tunnel]; i < starts[tunnel + 1]; i = data[i]) {
            if (wet(carver, blocks, chunkX, chunkZ, data[i + 1])) continue;
            for (int j = i + 2; j < data[i]; j++) {
                int column = data[j];
                int x = column >>> 20, z = column >> 16 & 15;
                boolean top = false;
                for (int y = column >> 8 & 255; y >= (column & 255); y--) {
                    // Forge passes the Y below the actual array cell to both hooks.
                    int index = (x * 16 + z) * 256 + y + 1;
                    top = carver.chunker$dig(blocks, index, x, y, z, chunkX, chunkZ, top);
                }
            }
        }
    }

    private static boolean wet(Carver carver, Block[] blocks, int chunkX, int chunkZ, int bounds) {
        int x0 = bounds & 15, x1 = bounds >> 4 & 15;
        int z0 = bounds >> 8 & 15, z1 = bounds >> 12 & 15;
        int bottom = bounds >> 16 & 255, upper = bounds >>> 24;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                int base = (x * 16 + z) * 256;
                boolean edge = x == x0 || x == x1 || z == z0 || z == z1;
                for (int y = upper; y >= bottom; y--) {
                    if (carver.chunker$ocean(blocks, base + y, x, y, z, chunkX, chunkZ)) return true;
                    if (!edge && y != bottom) y = bottom + 1;
                }
            }
        }
        return false;
    }
}
