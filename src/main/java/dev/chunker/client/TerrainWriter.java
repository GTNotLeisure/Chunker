package dev.chunker.client;

import static dev.chunker.terrain.TerrainFrame.CELLS;
import static dev.chunker.terrain.TerrainFrame.COLUMNS;
import static dev.chunker.terrain.TerrainFrame.SECTIONS;

import java.lang.reflect.Method;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.BiomeGenBase;

import dev.chunker.mixins.late.LegacyModelsAccessor;
import dev.chunker.terrain.TerrainFrame;
import gnu.trove.map.hash.TIntLongHashMap;
import gnu.trove.map.hash.TLongLongHashMap;

public class TerrainWriter {

    public static final int BUSY = -1;
    private final Object runtime;
    private final Method ingest;
    private final Method capacity;
    private final Method registerBlock;
    private final Method registerBiome;
    private final boolean sky;
    // Sentinel for uncached entries because index zero is a valid palette entry; avoids boxing per column or span.
    private static final long UNKNOWN = -1L;
    private final TLongLongHashMap materials = new TLongLongHashMap(128, 0.5f, 0, UNKNOWN);
    private final TIntLongHashMap biomes = new TIntLongHashMap(64, 0.5f, 0, UNKNOWN);
    private final long[] biomeBits = new long[COLUMNS];
    private final long[] topBits = new long[COLUMNS];
    private final StaticMaterials ordinary = new StaticMaterials(this::material);

    public TerrainWriter(Object runtime, Method ingest, Method capacity, Method registerBlock, Method registerBiome,
        boolean sky) {
        this.runtime = runtime;
        this.ingest = ingest;
        this.capacity = capacity;
        this.registerBlock = registerBlock;
        this.registerBiome = registerBiome;
        this.sky = sky;
    }

    /**
     * Submits a terrain frame to the Roxy runtime and returns a bitmask of sections that still
     * require Roxy capture, or {@link #BUSY} if the runtime queue has no room.
     */
    public int submit(TerrainFrame frame) throws Exception {
        // Ensure there is room for all sections in the column before registering models; the renderer is the only
        // producer.
        if ((int) capacity.invoke(runtime) < SECTIONS) return BUSY;
        for (int i = 0; i < COLUMNS; i++) biomeBits[i] = biome(frame.biomes()[i]);
        var layers = frame.surface() == null ? voxels(frame.sections()) : columns(frame);
        int capture = 0;
        for (int sy = 0; sy < SECTIONS; sy++) {
            if (layers[sy] == null) capture |= 1 << sy;
            else ingest.invoke(
                runtime,
                frame.pos()
                    .x(),
                sy,
                frame.pos()
                    .z(),
                layers[sy]);
        }
        return capture;
    }

    private long[][] voxels(long[][] sections) throws Exception {
        var layers = new long[SECTIONS][];
        long[] air = null;
        int top = SECTIONS - 1;
        // Share one read-only air buffer across all empty sections above the terrain.
        while (top > 0 && sections[top] == null) {
            if (air == null) air = uniform(sky ? 15L << 56 : 0L);
            layers[top--] = air;
        }
        boolean capture = false;
        for (int sy = 0; sy <= top; sy++) {
            if (sections[sy] != null) layers[sy] = ordinary.map(sections[sy], biomeBits, sky);
            capture |= layers[sy] == null;
        }
        // Leave one section for capture so the queue update replaces any pending or partially captured column; prefer
        // an empty top section.
        if (!capture) layers[SECTIONS - 1] = null;
        return layers;
    }

    private long[][] columns(TerrainFrame frame) throws Exception {
        var columns = frame.surface();
        int lowest = 255, highest = -1;
        for (int i = 0; i < COLUMNS; i++) {
            int height = height(columns[i]);
            lowest = Math.min(lowest, height);
            highest = Math.max(highest, Math.max(height, water(columns[i])));
            topBits[i] = material(columns[i] >>> 18);
        }
        long stone = material(TerrainFrame.state(Block.getIdFromBlock(Blocks.stone), 0));
        long water = material(TerrainFrame.state(Block.getIdFromBlock(Blocks.water), 0));
        long[] solid = null, empty = null;
        var layers = new long[SECTIONS][];
        // The runtime never mutates submitted arrays, so uniform solid or empty vertical sections can share a single
        // buffer.
        for (int sy = 0; sy < SECTIONS; sy++) {
            int base = sy << 4;
            long[] cells;
            if (base > highest) {
                if (empty == null) empty = uniform(sky ? 15L << 56 : 0L);
                cells = empty;
            } else if (base + 15 < lowest) {
                if (solid == null) solid = uniform(stone);
                cells = solid;
            } else {
                cells = surface(columns, base, stone, water);
            }
            layers[sy] = cells;
        }
        if (frame.details() != null) {
            for (long span : frame.details()) {
                int column = (int) span & 255;
                long state = material(span >>> 24) | biomeBits[column];
                for (int y = TerrainFrame.minY(span); y <= TerrainFrame.maxY(span); y++) {
                    int sy = y >>> 4;
                    long[] data = layers[sy];
                    if (data == solid || data == empty) layers[sy] = data = data.clone();
                    int cell = (y & 15) * COLUMNS + column;
                    data[cell] = state | (data[cell] & 0xFF00000000000000L);
                }
            }
        }
        return layers;
    }

    private long[] uniform(long state) {
        var cells = new long[CELLS];
        for (int i = 0; i < COLUMNS; i++) cells[i] = state | biomeBits[i];
        for (int n = COLUMNS; n < CELLS; n *= 2) System.arraycopy(cells, 0, cells, n, n);
        return cells;
    }

    private long[] surface(long[] columns, int base, long stone, long water) {
        var cells = new long[CELLS];
        for (int i = 0; i < COLUMNS; i++) {
            int top = height(columns[i]), sea = water(columns[i]);
            long biome = biomeBits[i];
            for (int y = base, n = i; y < base + 16; y++, n += COLUMNS) {
                if (y < top) cells[n] = biome | stone;
                else if (y == top) cells[n] = biome | topBits[i];
                else {
                    int depth = Math.max(0, sea - y + 1);
                    long light = sky ? Math.max(0, 15 - depth * 3) : 0;
                    cells[n] = biome | (depth == 0 ? 0 : water) | light << 56;
                }
            }
        }
        return cells;
    }

    private static int height(long column) {
        return ((int) (column >>> 9) & 511) - 1;
    }

    private static int water(long column) {
        return ((int) column & 511) - 1;
    }

    private long biome(int id) throws ReflectiveOperationException {
        var registry = BiomeGenBase.getBiomeGenArray();
        if (id < 0 || id >= registry.length || registry[id] == null) id = BiomeGenBase.plains.biomeID;
        long known = biomes.get(id);
        if (known != UNKNOWN) return known;
        int index = (int) registerBiome.invoke(runtime, id);
        if (index < 0 || index >= 512) throw new IllegalStateException("Voxy biome palette overflow");
        long bits = (long) index << 47;
        biomes.put(id, bits);
        return bits;
    }

    private long material(long state) throws Exception {
        if (state == 0) return 0;
        long known = materials.get(state);
        if (known != UNKNOWN) return known;
        Block block = Block.getBlockById(TerrainFrame.id(state));
        if (block == null || block == Blocks.air) return 0;
        String name = Block.blockRegistry.getNameForObject(block);
        int meta = TerrainFrame.meta(state);
        LegacyModelsAccessor.chunker$capture(name, meta);
        int opacity = Math.max(0, Math.min(15, block.getLightOpacity()));
        int index = (int) registerBlock
            .invoke(runtime, name, meta, opacity, LegacyModelsAccessor.chunker$rebake(name, meta), "");
        if (index < 0 || index >= 1 << 20) throw new IllegalStateException("Voxy block palette overflow");
        long bits = (long) index << 27;
        materials.put(state, bits);
        return bits;
    }
}
