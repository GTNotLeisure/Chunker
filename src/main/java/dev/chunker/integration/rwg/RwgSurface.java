package dev.chunker.integration.rwg;

import static dev.chunker.terrain.TerrainFrame.COLUMNS;
import static dev.chunker.terrain.TerrainFrame.MAX_DETAILS;

import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReferenceArray;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.BiomeGenBase;

import dev.chunker.area.ChunkPos;
import dev.chunker.integration.vegetation.RwgVegetation;
import dev.chunker.terrain.TerrainFrame;
import rwg2.biomes.realistic.RealisticBiomeBase;
import rwg2.biomes.realistic.ocean.RealisticBiomeIslandVolcano;
import rwg2.util.CellNoise;
import rwg2.util.ContinentalNoise;
import rwg2.util.NoiseGenerator;
import rwg2.world.ChunkGeneratorRealistic;
import rwg2.world.ChunkManagerRealistic;

public class RwgSurface {

    private static final int HEIGHT = 256;
    private static final int GRID_SIDE = 64;

    // Marker interface allowing these preview subclasses to bypass RWG's world initialization hooks.
    public interface Detached {
    }

    private record GridPoint(int x, int z, RealisticBiomeBase biome) {}

    private static class ColumnGenerator extends ChunkGeneratorRealistic implements Detached {

        private ColumnGenerator(ChunkManagerRealistic manager, long seed, boolean continents) {
            super(manager, seed, continents);
        }
    }

    private final boolean continents;
    private final Map<Block, Integer> ids;
    private final int stone;
    private final ColumnManager manager;
    private final ChunkGeneratorRealistic generator;
    private final NoiseGenerator noise;
    private final CellNoise cell;
    private final Random random = new Random();
    private final RealisticBiomeBase[] biomeData = new RealisticBiomeBase[COLUMNS];
    private final BiomeGenBase[] base = new BiomeGenBase[COLUMNS];
    private final Block[] blocks = new Block[COLUMNS * HEIGHT];
    private final byte[] metadata = new byte[COLUMNS * HEIGHT];
    private final int[] tops = new int[COLUMNS];
    private final long[] walls = new long[MAX_DETAILS];

    private static class ColumnManager extends ChunkManagerRealistic implements Detached {

        private final AtomicReferenceArray<GridPoint> grid;
        private final float[] rivers = new float[COLUMNS];
        private final long[] continentKeys = new long[COLUMNS];
        private final float[] continentValues = new float[COLUMNS];

        private ColumnManager(long seed, boolean continents, AtomicReferenceArray<GridPoint> grid) {
            super(seed, continents);
            this.grid = grid;
            Arrays.fill(continentKeys, Long.MIN_VALUE);
        }

        @Override
        public RealisticBiomeBase getBiomeDataAt(int x, int z) {
            // Cache samples on the 8-block lattice shared by terrain interpolation and vegetation placement.
            if (((x | z) & 7) != 0) return super.getBiomeDataAt(x, z);
            int slot = ((z >> 3) & (GRID_SIDE - 1)) * GRID_SIDE + ((x >> 3) & (GRID_SIDE - 1));
            var point = grid.get(slot);
            if (point != null && point.x == x && point.z == z) return point.biome;
            var biome = super.getBiomeDataAt(x, z);
            grid.set(slot, new GridPoint(x, z, biome));
            return biome;
        }

        @Override
        public float getContinentValue(int x, int z) {
            // Cache continent values from the height pass for reuse during river painting and local biome lookups.
            int index = (z & 15) * 16 + (x & 15);
            long key = ChunkPos.key(x, z);
            if (continentKeys[index] != key) {
                continentValues[index] = super.getContinentValue(x, z);
                continentKeys[index] = key;
            }
            return continentValues[index];
        }

        @Override
        public float getRiverStrength(int x, int z, float[] sample) {
            float strength = super.getRiverStrength(x, z, sample);
            rivers[(z & 15) * 16 + (x & 15)] = -strength;
            return strength;
        }
    }

    public RwgSurface(long seed, boolean continents, Map<Block, Integer> ids) {
        this(seed, continents, ids, null, new AtomicReferenceArray<>(GRID_SIDE * GRID_SIDE));
    }

    private RwgSurface(long seed, boolean continents, Map<Block, Integer> ids, NoiseGenerator sharedNoise,
        AtomicReferenceArray<GridPoint> grid) {
        this.continents = continents;
        this.ids = ids;
        stone = ids.get(Blocks.stone);
        manager = new ColumnManager(seed, continents, grid);
        generator = new ColumnGenerator(manager, seed, continents);
        noise = sharedNoise == null ? RwgNoise.detachedNoise(seed) : sharedNoise;
        cell = new CellNoise(seed, (short) 0);
        cell.setUseDistance(true);
    }

    public RwgSurface fork() {
        // Share the read-only noise table across workers while giving each worker its own manager, generator, and
        // column buffers.
        return RwgNoise.withMode(
            RwgNoise.simplex(noise),
            () -> new RwgSurface(cell.getSeed(), continents, ids, noise, manager.grid));
    }

    public TerrainFrame sample(int dimension, ChunkPos pos, RwgVegetation vegetation) {
        int x = pos.x() << 4, z = pos.z() << 4;
        Arrays.fill(biomeData, null);
        var heights = generator.getNewNoise(manager, x, z, biomeData);
        prepare(x, z, heights);
        random.setSeed(pos.x() * 0x4f9939f508L + pos.z() * 0x1ef1565bd5L);
        for (int i = 0; i < COLUMNS; i++) paint(i, x + (i & 15), z + (i >>> 4), heights);

        var surface = new long[COLUMNS];
        var biomes = new int[COLUMNS];
        for (int i = 0; i < COLUMNS; i++) {
            biomes[i] = base[i].biomeID;
            surface[i] = readColumn(i);
        }
        var plants = vegetation.sample(pos, surface, biomeData, manager);
        return new TerrainFrame(dimension, pos, biomes, surface, null, details(plants));
    }

    private void prepare(int x, int z, float[] heights) {
        Arrays.fill(metadata, (byte) 0);
        for (int i = 0; i < COLUMNS; i++) {
            if (biomeData[i] == null) biomeData[i] = manager.getBiomeDataAt(x + (i & 15), z + (i >>> 4));
            base[i] = biomeData[i].baseBiome;
            // Heights and block arrays use x-major order, whereas biomes and transmitted columns use z-major order.
            tops[transpose(i)] = RwgColumns.fill(blocks, i, heights[i]);
        }
    }

    private void paint(int i, int x, int z, float[] heights) {
        var biome = biomeData[i];
        float river = manager.rivers[i];
        if (river > 0.05f && biome.riverBiome != null
            && (!continents || manager.getContinentValue(x, z) >= 24f)
            && river + noise.noise2(x / 10f, z / 10f) * 0.15f > 0.8f) {
            base[i] = biome.riverBiome;
        }
        // RWG2's rReplace expects world (x, z) followed by local (z, x).
        if (biome instanceof RealisticBiomeIslandVolcano volcano && continents) {
            paintVolcano(volcano, i, x, z, heights, river);
        } else {
            biome.rReplace(blocks, metadata, x, z, z & 15, x & 15, -1, null, random, noise, cell, heights, river, base);
        }

        // Place bedrock using the same RNG calls as RWG so the random sequence stays aligned for subsequent columns.
        int start = transpose(i) * HEIGHT;
        blocks[start] = Blocks.bedrock;
        for (int bound = 2; bound <= 5; bound++) blocks[start + random.nextInt(bound)] = Blocks.bedrock;
    }

    private void paintVolcano(RealisticBiomeIslandVolcano volcano, int i, int x, int z, float[] heights, float river) {
        long coordinates = manager.getVolcanoCoordinates(x, z);
        if (coordinates == Long.MIN_VALUE) {
            var biome = manager.getBiomeDataAt(x, z);
            if (biome == volcano) biome = manager.getVolcanoUnderlyingBiome(x, z);
            if (biome == null) biome = volcano;
            base[i] = biome.baseBiome;
            biome.rReplace(blocks, metadata, x, z, z & 15, x & 15, -1, null, random, noise, cell, heights, river, base);
            return;
        }

        float localX = ContinentalNoise.unpackVolcanoX(coordinates);
        float localZ = ContinentalNoise.unpackVolcanoY(coordinates);
        float underlying = manager.getVolcanoUnderlyingHeight(x, z);
        int depth = volcano.isInsideLavaFill(noise, localX, localZ) ? 6
            : Math.max(1, (int) heights[transpose(i)] - (int) underlying);
        volcano.rReplaceAt(
            blocks,
            metadata,
            x,
            z,
            z & 15,
            x & 15,
            -1,
            null,
            random,
            noise,
            cell,
            heights,
            river,
            base,
            localX,
            localZ,
            manager.getVolcanoBaseHeight(x, z),
            underlying,
            depth);
    }

    private long readColumn(int index) {
        int start = transpose(index) * HEIGHT;
        // Scan upward first in case surface painters added snow layers or lava above the initial stone height.
        int y = tops[index];
        while (y < HEIGHT - 1 && !isAir(blocks[start + y + 1])) y++;
        while (y > 0 && isAir(blocks[start + y])) y--;
        int water = -1;
        if (isWater(blocks[start + y])) {
            water = y;
            while (y > 0 && isWater(blocks[start + y])) y--;
        }
        tops[index] = y;
        return TerrainFrame.column(state(start + y), y, water);
    }

    private long[] details(long[] plants) {
        int plantCount = plants == null ? 0 : plants.length;
        int limit = MAX_DETAILS - plantCount;
        int count = 0;
        for (int i = 0; i < COLUMNS && count < limit; i++) {
            int start = transpose(i) * HEIGHT;
            int bottom = exposedBottom(i, start);
            int y = tops[i] - 1;
            while (y >= bottom && count < limit) {
                int top = y;
                Block block = blocks[start + y];
                byte meta = metadata[start + y];
                do {
                    y--;
                } while (y >= bottom && blocks[start + y] == block && metadata[start + y] == meta);
                if (isAir(block) || block == Blocks.stone && meta == 0) continue;
                walls[count++] = TerrainFrame.span(i, y + 1, top, state(start + top));
            }
        }
        if (count == 0) return plants;
        var result = Arrays.copyOf(walls, count + plantCount);
        if (plantCount > 0) System.arraycopy(plants, 0, result, count, plantCount);
        return result;
    }

    private int exposedBottom(int i, int start) {
        int x = i & 15, z = i >>> 4;
        // Retain up to 8 blocks of depth along chunk borders where neighboring column heights are not available.
        int bottom = x == 0 || x == 15 || z == 0 || z == 15 ? tops[i] - 8 : tops[i];
        if (x != 0) bottom = Math.min(bottom, tops[i - 1] + 1);
        if (x != 15) bottom = Math.min(bottom, tops[i + 1] + 1);
        if (z != 0) bottom = Math.min(bottom, tops[i - 16] + 1);
        if (z != 15) bottom = Math.min(bottom, tops[i + 16] + 1);
        if (blocks[start + tops[i]] == Blocks.snow_layer) bottom = Math.min(bottom, tops[i] - 1);
        return Math.max(0, bottom);
    }

    private long state(int index) {
        Integer id = ids.get(blocks[index]);
        return id == null ? TerrainFrame.state(stone, 0) : TerrainFrame.state(id, metadata[index] & 255);
    }

    private static int transpose(int index) {
        return (index & 15) * 16 + (index >>> 4);
    }

    private static boolean isAir(Block block) {
        return block == null || block == Blocks.air;
    }

    private static boolean isWater(Block block) {
        return block == Blocks.water || block == Blocks.flowing_water;
    }
}
