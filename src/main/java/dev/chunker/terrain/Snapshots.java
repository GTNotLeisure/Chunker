package dev.chunker.terrain;

import static dev.chunker.terrain.TerrainFrame.CELLS;
import static dev.chunker.terrain.TerrainFrame.COLUMNS;
import static dev.chunker.terrain.TerrainFrame.SECTIONS;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Supplier;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import dev.chunker.area.ChunkPos;
import gnu.trove.set.hash.TIntHashSet;

public class Snapshots {

    private static final MethodHandle EXTENDED_ID = findExtendedId();

    private static final byte[] DARK = new byte[CELLS / 2];
    private static final byte[] SKY = new byte[CELLS / 2];

    static {
        Arrays.fill(SKY, (byte) 0xFF);
    }

    private Snapshots() {}

    // EndlessIDs exposes the complete 24-bit ID and forbids vanilla block-array access.
    private static MethodHandle findExtendedId() {
        try {
            var signature = MethodType.methodType(int.class, int.class, int.class, int.class);
            return MethodHandles.publicLookup()
                .findVirtual(ExtendedBlockStorage.class, "eid$getID", signature);
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            return null;
        }
    }

    private static int extendedId(ExtendedBlockStorage source, int x, int y, int z) {
        try {
            return (int) EXTENDED_ID.invokeExact(source, x, y, z);
        } catch (RuntimeException | Error error) {
            throw error;
        } catch (Throwable error) {
            throw new IllegalStateException("Could not read extended block ID", error);
        }
    }

    public static TerrainFrame capture(Chunk chunk) {
        return capture(chunk, null);
    }

    // Only the private, unregistered chunk produced by a stage-one Anvil read may be scanned off thread.
    private static class Staged {

        private final TIntHashSet ids = new TIntHashSet();
        private final long[][] sections = new long[SECTIONS][];
        private final boolean sky;

        private Staged(boolean sky) {
            this.sky = sky;
        }

        private boolean canonical(int id) {
            return blockId(Block.getBlockById(id)) == id;
        }
    }

    public static Supplier<TerrainFrame> stage(Chunk chunk, boolean sky) {
        if (EXTENDED_ID == null || chunk.getClass() != Chunk.class || chunk.isChunkLoaded) return null;
        var storage = chunk.getBlockStorageArray();
        var staged = new Staged(sky);
        var ids = new SectionIds(staged.ids);
        for (int sy = 0; sy < SECTIONS; sy++) {
            var source = storage[sy];
            if (source == null) continue;
            if (source.getClass() != ExtendedBlockStorage.class) return null;
            staged.sections[sy] = section(source, sky, ids);
        }
        // Bind the scan to its source. Only the server may resolve biome and registry entries.
        return () -> capture(chunk, staged);
    }

    private static TerrainFrame capture(Chunk chunk, Staged staged) {
        int[] biomes = new int[COLUMNS];
        var manager = chunk.worldObj.getWorldChunkManager();
        for (int i = 0; i < COLUMNS; i++) {
            var biome = chunk.getBiomeGenForWorldCoords(i & 15, i >> 4, manager);
            biomes[i] = biome == null ? 0 : biome.biomeID;
        }
        boolean sky = !chunk.worldObj.provider.hasNoSky;
        long[][] sections;
        // Resolve aliases and missing IDs on the server. Unusual registries keep the normal capture path.
        if (staged != null && staged.sky == sky && staged.ids.forEach(staged::canonical)) {
            sections = staged.sections;
        } else {
            sections = new long[SECTIONS][];
            var storage = chunk.getBlockStorageArray();
            var ids = EXTENDED_ID == null ? null : new SectionIds(null);
            for (int sy = 0; sy < SECTIONS; sy++) {
                if (storage[sy] != null) sections[sy] = section(storage[sy], sky, ids);
            }
        }
        return new TerrainFrame(
            chunk.worldObj.provider.dimensionId,
            new ChunkPos(chunk.xPosition, chunk.zPosition),
            biomes,
            null,
            sections,
            null,
            chunk.isTerrainPopulated);
    }

    private static long[] section(ExtendedBlockStorage source, boolean sky, SectionIds ids) {
        boolean hasSky = sky && source.getSkylightArray() != null;
        return source.isEmpty() ? lighting(source, hasSky) : blocks(source, hasSky, ids);
    }

    // Registry aliases and missing IDs must be resolved against the current snapshot.
    private static class SectionIds {

        private final int[] keys = new int[64];
        private final int[] values = new int[keys.length];

        private final TIntHashSet staged;

        private SectionIds(TIntHashSet staged) {
            this.staged = staged;
        }

        private int resolve(int raw) {
            int slot = raw & (keys.length - 1);
            if (keys[slot] != raw + 1) {
                if (staged == null) values[slot] = blockId(Block.getBlockById(raw));
                else {
                    staged.add(raw);
                    values[slot] = raw;
                }
                keys[slot] = raw + 1;
            }
            return values[slot];
        }
    }

    private static int blockId(Block block) {
        return block == null || block == Blocks.air ? 0 : Block.getIdFromBlock(block);
    }

    private static long[] blocks(ExtendedBlockStorage source, boolean hasSky, SectionIds ids) {
        boolean extended = ids != null && source.getClass() == ExtendedBlockStorage.class;
        var cells = new long[CELLS];
        Block previous = null;
        int previousRaw = -1, id = 0;
        for (int n = 0; n < CELLS; n++) {
            int x = n & 15, z = (n >>> 4) & 15, y = n >>> 8;
            if (extended) {
                int raw = extendedId(source, x, y, z);
                if (raw != previousRaw) {
                    previousRaw = raw;
                    id = ids.resolve(raw);
                }
            } else {
                var block = source.getBlockByExtId(x, y, z);
                if (block != previous) {
                    id = blockId(block);
                    previous = block;
                }
            }
            long state = id <= 0 ? 0 : TerrainFrame.state(id, source.getExtBlockMetadata(x, y, z));
            cells[n] = voxel(source, hasSky, state, x, y, z);
        }
        return cells;
    }

    private static boolean uniform(NibbleArray light, byte[] expected) {
        return light != null && light.getClass() == NibbleArray.class && Arrays.equals(light.data, expected);
    }

    // Air may carry torch light or shadows. Allocate only when a cell differs from the implicit empty layer.
    private static long[] lighting(ExtendedBlockStorage source, boolean hasSky) {
        // The normal empty layer needs no per-voxel queries. Custom storage retains its own getters.
        if (source.getClass() == ExtendedBlockStorage.class && uniform(source.getBlocklightArray(), DARK)
            && (!hasSky || uniform(source.getSkylightArray(), SKY))) return null;
        long uniform = TerrainFrame.voxel(0, hasSky ? 15 : 0, 0);
        long[] cells = null;
        for (int n = 0; n < CELLS; n++) {
            long value = voxel(source, hasSky, 0, n & 15, n >>> 8, (n >>> 4) & 15);
            if (cells == null) {
                if (value == uniform) continue;
                cells = new long[CELLS];
                if (hasSky) Arrays.fill(cells, 0, n, uniform);
            }
            cells[n] = value;
        }
        return cells;
    }

    private static long voxel(ExtendedBlockStorage source, boolean hasSky, long state, int x, int y, int z) {
        return TerrainFrame
            .voxel(state, hasSky ? source.getExtSkylightValue(x, y, z) : 0, source.getExtBlocklightValue(x, y, z));
    }

    /** Snapshot by identity on the server thread so detached samplers never query the live registry. */
    public static Map<Block, Integer> blockIds() {
        var ids = new IdentityHashMap<Block, Integer>();
        for (Object value : Block.blockRegistry) {
            if (value instanceof Block block) ids.put(block, Block.getIdFromBlock(block));
        }
        return Collections.unmodifiableMap(ids);
    }

    public static long material(Block block, int meta) {
        return TerrainFrame.state(Block.getIdFromBlock(block), meta);
    }

    public static long surfaceMaterial(BiomeGenBase biome) {
        Block top = biome.topBlock;
        return top == null || top == Blocks.air ? material(Blocks.stone, 0) : material(top, biome.field_150604_aj);
    }

    public static long surface(long top, long seabed, int y, int seaLevel) {
        int height = Math.max(0, Math.min(255, y));
        boolean wet = height < seaLevel;
        return TerrainFrame.column(wet ? seabed : top, height, wet ? seaLevel : -1);
    }
}
