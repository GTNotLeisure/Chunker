package dev.chunker.integration;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.LongAdder;

import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.gen.feature.WorldGenMinable;
import net.minecraftforge.event.terraingen.OreGenEvent;

import cpw.mods.fml.common.eventhandler.Event.Result;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import dev.chunker.api.worldgen.GenerationSeries;
import dev.chunker.server.ChunkAccess;

/** Detached geometry for the two size-32 decorator passes. No world or live RNG enters the cursor. */
public class OrePlanning {

    private static final int SIZE = 32;
    private static final long SCRAMBLE = 0x5deece66dL;
    private static final GenerationSeries<Snapshot, Vein> SERIES = GenerationSeries
        .register("chunker:decorator_veins", Cursor::new);
    private static final LongAdder MATCHED = new LongAdder();

    private record Snapshot(int x, int z, long integers, long doubles, boolean wrapped) {}

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void generate(OreGenEvent.GenerateMinable event) {
        if (event.type == null) return;
        int count = switch (event.type) {
            case DIRT -> 10;
            case GRAVEL -> 5;
            default -> 0;
        };
        if (count == 0 || ChunkAccess.populationBatch(event.world) == null) return;
        SERIES.cancel(event.world);
        if (event.getResult() == Result.DENY || event.generator == null
            || event.rand == null
            || event.generator.getClass() != WorldGenMinable.class) return;
        var random = event.rand;
        boolean wrapped = random instanceof PlantOffsets.Wrapped;
        if (!wrapped && (!(event.world instanceof WorldServer server)
            || server.theChunkProviderServer.currentChunkProvider == null
            || !server.theChunkProviderServer.currentChunkProvider.getClass()
                .getName()
                .equals("rwg2.world.ChunkGeneratorRealistic")))
            return;
        long doubles = RandomSeed.readDoubles(random);
        long integers = wrapped ? RandomSeed.read(((PlantOffsets.Wrapped) random).chunker$parent()) : doubles;
        if (integers < 0 || doubles < 0) return;
        SERIES.start(
            event.world,
            new Snapshot(event.worldX, event.worldZ, integers, doubles, wrapped),
            wrapped ? 2 * count : count);
    }

    @SubscribeEvent
    public void finish(OreGenEvent.Post event) {
        SERIES.cancel(event.world);
    }

    public static Vein take(World world, double x0, double x1, double y0, double y1, double z0, double z1) {
        var plan = SERIES.takeNext(world)
            .orElse(null);
        if (plan == null || plan.x0 != x0
            || plan.x1 != x1
            || plan.y0 != y0
            || plan.y1 != y1
            || plan.z0 != z0
            || plan.z1 != z1) return null;
        MATCHED.increment();
        return plan;
    }

    public static long preparedCount() {
        return SERIES.preparedCount();
    }

    public static long claimedCount() {
        return SERIES.claimedCount();
    }

    public static long matchedCount() {
        return MATCHED.sum();
    }

    private static class Cursor implements GenerationSeries.Cursor<Vein> {

        private final Snapshot origin;
        private final Random integers;
        private final Random doubles;
        private final short[] rows = new short[(SIZE + 1) * 36];

        private Cursor(Snapshot origin) {
            this.origin = origin;
            integers = new Random(origin.integers() ^ SCRAMBLE);
            doubles = origin.wrapped() ? new Random(origin.doubles() ^ SCRAMBLE) : integers;
        }

        @Override
        public void skip() {
            integers.nextInt(16);
            integers.nextInt(origin.wrapped() ? 256 : 64);
            integers.nextInt(16);
            doubles.nextFloat();
            integers.nextInt(3);
            integers.nextInt(3);
            RandomSeed.skipDoubles(doubles, SIZE + 1);
        }

        @Override
        public Vein next() {
            int x = origin.x() + integers.nextInt(16);
            int y = integers.nextInt(origin.wrapped() ? 256 : 64);
            int z = origin.z() + integers.nextInt(16);
            float angle = doubles.nextFloat() * (float) Math.PI;
            return new Vein(x, y, z, angle, integers, doubles, rows);
        }
    }

    /** Each packed row is a contiguous Z interval in the original sphere's X/Y traversal. */
    public static class Vein {

        private final double x0, x1, y0, y1, z0, z1;
        private final double[] radii = new double[SIZE + 1];
        private final short[] offsets = new short[SIZE + 2];
        private final short[] rows;
        private final int baseX, baseY, baseZ;
        private final long localSpheres;

        private Vein(int x, int y, int z, float angle, Random integers, Random doubles, short[] scratch) {
            baseX = x;
            baseY = y - 8;
            baseZ = z;
            float dx = MathHelper.sin(angle) * 4.0F;
            float dz = MathHelper.cos(angle) * 4.0F;
            x0 = (float) (x + 8) + dx;
            x1 = (float) (x + 8) - dx;
            z0 = (float) (z + 8) + dz;
            z1 = (float) (z + 8) - dz;
            y0 = y + integers.nextInt(3) - 2;
            y1 = y + integers.nextInt(3) - 2;
            int count = 0;
            long local = 0;
            for (int step = 0; step <= SIZE; step++) {
                double cx = x0 + (x1 - x0) * step / SIZE;
                double cy = y0 + (y1 - y0) * step / SIZE;
                double cz = z0 + (z1 - z0) * step / SIZE;
                double scale = doubles.nextDouble() * 2.0;
                double radius = (MathHelper.sin(step * (float) Math.PI / SIZE) + 1.0F) * scale * 0.5 + 0.5;
                radii[step] = radius;
                int first = count;
                count = append(scratch, first, cx, cy, cz, radius);
                if (first != count && singleSection(scratch, first, count)) local |= 1L << step;
                offsets[step + 1] = (short) count;
            }
            localSpheres = local;
            rows = Arrays.copyOf(scratch, count);
        }

        // Only geometry crosses threads. A local sphere can still encounter a different live section after a write.
        private boolean singleSection(short[] scratch, int first, int end) {
            int head = scratch[first] & 65535;
            int x = x(head), y = y(head), z = z(head);
            if ((y & ~255) != 0) return false;
            for (int i = first; i < end; i++) {
                int row = scratch[i] & 65535;
                int from = z(row);
                if (((x ^ x(row) | y ^ y(row) | z ^ from | z ^ (from + (row >>> 12))) & ~15) != 0) return false;
            }
            return true;
        }

        public boolean singleSection(int step) {
            return (localSpheres & 1L << step) != 0;
        }

        private int append(short[] scratch, int count, double cx, double cy, double cz, double radius) {
            int lastX = (int) Math.floor(cx + radius - 0.5);
            int lastY = (int) Math.floor(cy + radius - 0.5);
            int lastZ = (int) Math.floor(cz + radius - 0.5);
            int firstY = (int) Math.ceil(cy - radius - 0.5);
            int firstZ = (int) Math.ceil(cz - radius - 0.5);
            for (int x = (int) Math.ceil(cx - radius - 0.5); x <= lastX; x++) {
                double dx = (x + 0.5 - cx) / radius;
                if (dx * dx >= 1.0) continue;
                for (int y = firstY; y <= lastY; y++) {
                    double dy = (y + 0.5 - cy) / radius;
                    double xy = dx * dx + dy * dy;
                    if (xy >= 1.0) continue;
                    int lo = firstZ, hi = lastZ;
                    while (lo <= hi && outside(xy, lo, cz, radius)) lo++;
                    while (hi > lo && outside(xy, hi, cz, radius)) hi--;
                    if (lo > hi) continue;
                    int px = x - baseX, py = y - baseY, pz = lo - baseZ;
                    if (((px | py | pz | (hi - lo)) & ~15) != 0)
                        throw new IllegalStateException("Vein outside packed bounds");
                    scratch[count++] = (short) (px | py << 4 | pz << 8 | (hi - lo) << 12);
                }
            }
            return count;
        }

        private static boolean outside(double xy, int z, double center, double radius) {
            double dz = (z + 0.5 - center) / radius;
            return xy + dz * dz >= 1.0;
        }

        public boolean matches(int step, double radius) {
            return radii[step] == radius;
        }

        public int offset(int step) {
            return offsets[step];
        }

        public int row(int index) {
            return rows[index] & 0xffff;
        }

        public int x(int row) {
            return baseX + (row & 15);
        }

        public int y(int row) {
            return baseY + (row >>> 4 & 15);
        }

        public int z(int row) {
            return baseZ + (row >>> 8 & 15);
        }
    }
}
