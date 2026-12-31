package dev.chunker.integration;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.LongAdder;

import net.minecraft.world.World;

import dev.chunker.api.worldgen.GenerationSeries;

/** Numeric snapshot of one clipped GregTech vein. The live generator owns the materials and writes. */
public record OreLayers(int minX, int maxX, int minZ, int maxZ, int west, int east, int north, int south, int density,
    int bottom, int materials, long seed) {

    @FunctionalInterface
    public interface Placement {

        void place(int x, int z, int slot);
    }

    // Bits follow the placeCount slots for primary, secondary and between. Sporadic rolls are unconditional.
    private static final int[] MASKS = { 2, 2, 2, 6, 4, 5, 5, 1, 1 };
    private static final GenerationSeries<OreLayers, Layer> SERIES = GenerationSeries
        .register("chunker:gregtech_layers", Cursor::new);
    private static final LongAdder APPLIED = new LongAdder();

    public static GenerationSeries<?, ?> series() {
        return SERIES;
    }

    public static long appliedCount() {
        return APPLIED.sum();
    }

    public boolean start(World world) {
        long width = (long) maxX - minX, depth = (long) maxZ - minZ;
        return width > 0 && width <= 16
            && depth > 0
            && depth <= 16
            && width * depth >= 96
            && density > 0
            && seed != 0
            && SERIES.start(world, this, MASKS.length - 1);
    }

    public boolean apply(World world, Random random, long currentSeed, int level, int flags, Placement placement) {
        var layer = SERIES.takeNext(world)
            .orElse(null);
        if (layer == null || layer.input != this
            || layer.start != currentSeed
            || level != bottom + layer.index
            || flags != MASKS[layer.index]) return false;

        // A placement can throw. Restore both XSTR fields before exposing each candidate to GT.
        for (int i = 0; i < layer.cells.length; i++) {
            advance(random, layer.before[i]);
            int cell = layer.cells[i];
            placement.place(minX + (cell >> 6), minZ + (cell >> 2 & 15), cell & 3);
        }
        advance(random, layer.tail);
        APPLIED.increment();
        return true;
    }

    private static void advance(Random random, long previous) {
        random.setSeed(previous);
        random.nextInt(1);
    }

    private record Layer(OreLayers input, int index, long start, short[] cells, long[] before, long tail) {}

    private static class Cursor implements GenerationSeries.Cursor<Layer> {

        private final OreLayers input;
        private final int[] chanceX;
        private final int[] chanceZ;
        private final short[] cells = new short[256];
        private final long[] before = new long[256];
        private int index;
        private long state;
        private long previous;

        private Cursor(OreLayers input) {
            this.input = input;
            state = input.seed;
            chanceX = chances(input.minX, input.maxX, input.west, input.east);
            chanceZ = chances(input.minZ, input.maxZ, input.north, input.south);
            // The first layer is always native, giving the worker time to get ahead.
            skip();
        }

        private int[] chances(int min, int max, int low, int high) {
            var values = new int[max - min];
            for (int i = min; i < max; i++) {
                int distance = Math.max(Math.abs(low - i), Math.abs(high - i));
                values[i - min] = Math.max(1, distance / input.density);
            }
            return values;
        }

        // XSTR.nextInt tests the signed low word modulo the bound. Only a zero result is significant.
        private boolean roll(int bound) {
            previous = state;
            state ^= state << 21;
            state ^= state >>> 35;
            state ^= state << 4;
            return (int) state % bound == 0;
        }

        private boolean hit(int x, int z, int material) {
            return (roll(z) || roll(x)) && (input.materials & material) != 0;
        }

        private int select(int x, int z, int flags) {
            if ((flags & 1) != 0 && hit(x, z, 1)) return 0;
            if ((flags & 4) != 0 && hit(x, z, 4)) return 2;
            if ((flags & 2) != 0 && hit(x, z, 2)) return 1;
            return roll(7) && hit(x, z, 8) ? 3 : -1;
        }

        private int scan() {
            int flags = MASKS[index++];
            int count = 0;
            for (int x = 0; x < chanceX.length; x++) {
                for (int z = 0; z < chanceZ.length; z++) {
                    int slot = select(chanceX[x], chanceZ[z], flags);
                    if (slot < 0) continue;
                    cells[count] = (short) (x << 6 | z << 2 | slot);
                    before[count++] = previous;
                }
            }
            return count;
        }

        @Override
        public void skip() {
            scan();
        }

        @Override
        public Layer next() {
            int layer = index;
            long start = state;
            int count = scan();
            return new Layer(input, layer, start, Arrays.copyOf(cells, count), Arrays.copyOf(before, count), previous);
        }
    }
}
