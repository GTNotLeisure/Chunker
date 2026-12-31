package dev.chunker.integration;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

import net.minecraft.world.World;

import org.apache.commons.lang3.tuple.Pair;

import dev.chunker.api.worldgen.GenerationSeries;
import ganymedes01.etfuturum.core.utils.helpers.BlockPos;
import ganymedes01.etfuturum.core.utils.helpers.BlockPos.MutableBlockPos;
import ganymedes01.etfuturum.core.utils.helpers.DoublePerlinNoiseSampler;

/** Prepare only the outer-shell rejection test. The original loop owns cracks, layers, buds and writes. */
public class GeodePlanning {

    private static final int SIZE = 33;
    private static final long FULL_ROW = (1L << SIZE) - 1;
    private static final GenerationSeries<Input, Plane> PLANES = GenerationSeries
        .registerIndexed("chunker:geode_planes", GeodePlanning::prepare);

    private record Point(int x, int y, int z, int offset) {

        private double weight(int x, int y, int z) {
            double dx = x + 0.5D - this.x;
            double dy = y + 0.5D - this.y;
            double dz = z + 0.5D - this.z;
            return GeodeScan.inverseRoot(dx * dx + dy * dy + dz * dz + offset);
        }
    }

    // The generator creates a fresh read-only sampler for this call. It retains no RNG or world.
    private record Input(int x, int y, int z, Point[] points, DoublePerlinNoiseSampler sampler, double amplitude,
        double threshold) {}

    private record Plane(Input input, int z, long[] rows) {}

    private GeodePlanning() {}

    public static GenerationSeries<?, ?> planes() {
        return PLANES;
    }

    public static Iterable<BlockPos> positions(World world, BlockPos start, BlockPos end,
        List<Pair<BlockPos, Integer>> points, DoublePerlinNoiseSampler sampler, double amplitude, double threshold) {
        if (sampler.getClass() != DoublePerlinNoiseSampler.class || points.size() < 3
            || points.size() > 4
            || (long) end.getX() - start.getX() != SIZE - 1
            || (long) end.getY() - start.getY() != SIZE - 1
            || (long) end.getZ() - start.getZ() != SIZE - 1) return GeodeScan.positions(start, end);

        var copy = new Point[points.size()];
        int index = 0;
        for (var pair : points) {
            var p = pair.getLeft();
            if (p.getClass() != BlockPos.class) return GeodeScan.positions(start, end);
            copy[index++] = new Point(p.getX(), p.getY(), p.getZ(), pair.getRight());
        }
        var input = new Input(start.getX(), start.getY(), start.getZ(), copy, sampler, amplitude, threshold);
        // Process the first plane locally while the workers start on the rest.
        if (!PLANES.start(world, input, SIZE - 1)) return GeodeScan.positions(start, end);
        return () -> new Scan(world, input);
    }

    private static Plane prepare(Input input, int index) {
        int z = input.z + index + 1;
        var rows = new long[SIZE];
        for (int row = 0; row < SIZE; row++) {
            int y = input.y + row;
            long mask = 0;
            for (int column = 0; column < SIZE; column++) {
                int x = input.x + column;
                double noise = input.sampler.sample(x, y, z) * input.amplitude;
                double weight = 0.0D;
                // Preserve the generator's addition order and keep unordered values on the native path.
                for (var point : input.points) weight += point.weight(x, y, z) + noise;
                if (!(weight < input.threshold)) mask |= 1L << column;
            }
            rows[row] = mask;
        }
        return new Plane(input, z, rows);
    }

    private static class Scan implements Iterator<BlockPos> {

        private final MutableBlockPos position = new MutableBlockPos();
        private final World world;
        private final Input input;
        private int layer;
        private int row;
        private long remaining = FULL_ROW;
        private long[] rows;

        private Scan(World world, Input input) {
            this.world = world;
            this.input = input;
        }

        @Override
        public boolean hasNext() {
            while (remaining == 0) {
                if (layer >= SIZE) return false;
                if (++row == SIZE) {
                    if (++layer == SIZE) return false;
                    row = 0;
                    var plane = PLANES.takeNext(world)
                        .orElse(null);
                    rows = plane != null && plane.input == input && plane.z == input.z + layer ? plane.rows : null;
                }
                remaining = rows == null ? FULL_ROW : rows[row];
            }
            return true;
        }

        @Override
        public BlockPos next() {
            if (!hasNext()) throw new NoSuchElementException();
            int column = Long.numberOfTrailingZeros(remaining);
            remaining &= remaining - 1;
            position.setPos(input.x + column, input.y + row, input.z + layer);
            return position;
        }
    }
}
