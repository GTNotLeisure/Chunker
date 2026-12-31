package dev.chunker.terrain;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.gen.MapGenCaves;

import dev.chunker.api.worldgen.ChunkPyramid;
import dev.chunker.api.worldgen.ChunkStatus;

/**
 * The vanilla map loop reseeds each origin independently. Keep every origin that could touch the
 * target, in its original order. Only the server may inspect blocks or instantiate a structure.
 */
public class MapCandidates {

    public static final int RANGE = ChunkPyramid.GENERATION
        .radius(ChunkStatus.STRUCTURE_REFERENCES, ChunkStatus.STRUCTURE_STARTS);
    public static final int WIDTH = 2 * RANGE + 1;
    private static final int COUNT = WIDTH * WIDTH;

    public interface Source {

        MapCandidates chunker$candidates(int x, int z);
    }

    public interface Mineshaft {

        double chunker$chance();
    }

    public interface Cave {

        BiomeGenBase[] chunker$exchangeBiomes(BiomeGenBase[] columns);

        CavePath.Cursor chunker$exchangePaths(CavePath.Cursor paths);
    }

    private final long seed, scaleX, scaleZ;
    private final Class<?> randomType;
    private final CavePath[] paths = new CavePath[COUNT];
    private final BitSet caves = new BitSet(COUNT);
    private final BitSet mines = new BitSet(COUNT);

    private MapCandidates(long seed, Random random) {
        this.seed = seed;
        randomType = random.getClass();
        random.setSeed(seed);
        scaleX = random.nextLong();
        scaleZ = random.nextLong();
    }

    public boolean matches(Random random, long worldSeed, long xMultiplier, long zMultiplier) {
        return seed == worldSeed && scaleX == xMultiplier
            && scaleZ == zMultiplier
            && randomType == random.getClass()
            && supported(randomType);
    }

    private static boolean supported(Class<?> type) {
        return type == Random.class || type.getName()
            .equals("com.mitchej123.hodgepodge.util.StdLCG");
    }

    public int next(boolean cave, int from) {
        return (cave ? caves : mines).nextSetBit(from);
    }

    public CavePath path(int origin) {
        return paths[origin];
    }

    // Inherit the actual generator RNG, including Hodgepodge's different setSeed semantics.
    public static class Probe extends MapGenCaves {

        private static final byte KNOWN = 1;
        private static final byte TUNNEL = 2;
        private static final byte MINE = 4;

        // Start predicates depend only on the origin seed. Keep them across overlapping reference
        // windows, but never share tunnel geometry or touches between different target chunks.
        private final long[] originSeeds = new long[1024];
        private final byte[] starts = new byte[1024];
        private Class<?> randomType;
        private final Block[] scratch = new Block[65536];
        private boolean touches, tunnel, recording;
        private CavePath path;

        public MapCandidates scan(long seed, int x, int z) {
            // A replacement RNG may dispatch callbacks even from setSeed. Never enter it on a worker.
            if (!supported(rand.getClass())) return null;
            if (randomType != rand.getClass()) {
                Arrays.fill(starts, (byte) 0);
                randomType = rand.getClass();
            }
            var plan = new MapCandidates(seed, rand);
            path = null;
            int lastTunnel = -1;
            for (int i = 0; i < COUNT; i++) {
                int ax = x - RANGE + i / WIDTH, az = z - RANGE + i % WIDTH;
                long origin = ax * plan.scaleX ^ az * plan.scaleZ ^ seed;
                int slot = (az & 31) << 5 | (ax & 31);
                int start = originSeeds[slot] == origin ? starts[slot] : 0;
                if (start != 0) {
                    if ((start & MINE) != 0) plan.mines.set(i);
                    if ((start & TUNNEL) == 0) continue;
                }
                rand.setSeed(origin);
                touches = tunnel = false;
                func_151538_a(null, ax, az, x, z, scratch);
                if (touches) {
                    plan.caves.set(i);
                    if (path != null && path.valid()) {
                        plan.paths[i] = path;
                        path = null;
                    }
                }
                if (path != null) path.reset();
                if (tunnel) lastTunnel = i;

                // MapGenStructure consumes one value before the default mineshaft probability roll.
                // Distance, existing starts and the actual spawn test are still checked on the server.
                if (start == 0) {
                    rand.setSeed(origin);
                    rand.nextInt();
                    boolean mine = rand.nextDouble() < 0.004D;
                    if (mine) plan.mines.set(i);
                    originSeeds[slot] = origin;
                    starts[slot] = (byte) (KNOWN | (tunnel ? TUNNEL : 0) | (mine ? MINE : 0));
                }
            }
            // Preserve the last tunnel RNG, the final origin RNG and structure storage initialization.
            if (lastTunnel >= 0) {
                plan.caves.set(lastTunnel);
                plan.paths[lastTunnel] = null;
            }
            path = null;
            plan.caves.set(COUNT - 1);
            plan.mines.set(0);
            plan.mines.set(COUNT - 1);
            return plan;
        }

        @Override
        protected void func_151541_a(long seed, int x, int z, Block[] blocks, double px, double py, double pz,
            float radius, float yaw, float pitch, int step, int length, double vertical) {
            tunnel = true;
            // Only non-room roots start at step zero with an unspecified length. Recursive
            // branches share their root's program, including the RNG reused by Hodgepodge.
            boolean root = step == 0 && length == 0;
            if (root) {
                if (path == null) path = new CavePath(x, z);
                path.begin(seed);
                recording = true;
            }
            try {
                super.func_151541_a(seed, x, z, blocks, px, py, pz, radius, yaw, pitch, step, length, vertical);
            } finally {
                if (root) recording = false;
            }
        }

        public void trace(double x, double y, double z, float radius, int step, int length, double scale) {
            if (recording) path.slice(x, y, z, radius, step, length, scale);
        }

        @Override
        protected boolean isOceanBlock(Block[] data, int index, int x, int y, int z, int chunkX, int chunkZ) {
            // The first ocean check precedes every possible dig. Stop this origin before any live biome queries.
            if (recording) path.confirm(index);
            touches = true;
            return true;
        }

        @Override
        protected void digBlock(Block[] data, int index, int x, int y, int z, int chunkX, int chunkZ,
            boolean foundTop) {
            throw new IllegalStateException("Unexpected carve in map probe");
        }
    }
}
