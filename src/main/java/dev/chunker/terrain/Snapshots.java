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
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import dev.chunker.area.ChunkPos;
import gnu.trove.set.hash.TIntHashSet;

public class Snapshots {

    private static final MethodHandle EXTENDED_ID = findExtendedId();
    private static final MethodHandle EXTENDED_BIOMES = findExtendedBiomes();

    private static final byte[] DARK = new byte[CELLS / 2];
    private static final byte[] SKY = new byte[CELLS / 2];

    static {
        Arrays.fill(SKY, (byte) 0xFF);
    }

    private Snapshots() {}

    // EndlessIDs exposes full 24-bit block IDs through eid$getID and disallows direct vanilla block-array access.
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

    private static MethodHandle findExtendedBiomes() {
        try {
            return MethodHandles.publicLookup()
                .findVirtual(Chunk.class, "getBiomeShortArray", MethodType.methodType(short[].class));
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            return null;
        }
    }

    private static short[] extendedBiomes(Chunk chunk) {
        try {
            return (short[]) EXTENDED_BIOMES.invokeExact(chunk);
        } catch (RuntimeException | Error error) {
            throw error;
        } catch (Throwable error) {
            throw new IllegalStateException("Could not read extended biomes", error);
        }
    }

    /**
     * Captures a surface map from a chunk without triggering biome generation for missing columns.
     * Safe to call on detached Anvil chunks from reader threads or on loaded chunks on the server thread.
     */
    public static MapSurface map(Chunk chunk) {
        return map(chunk, null);
    }

    /**
     * Captures a surface map into an optional reusable buffer.
     * The caller must retain exclusive ownership of {@code reuse} until the returned surface is no longer needed.
     */
    public static MapSurface map(Chunk chunk, MapSurface reuse) {
        var surface = reuse == null ? new MapSurface() : reuse;
        if (reuse != null) {
            for (var layer : surface.layers()) {
                if (layer == null) break;
                Arrays.fill(layer, 0);
            }
        }
        int depth = 1;
        var extended = EXTENDED_BIOMES == null ? null : extendedBiomes(chunk);
        var vanilla = extended == null ? chunk.getBiomeArray() : null;
        var storage = chunk.getBlockStorageArray();
        int top = storage.length - 1;
        while (top >= 0 && (storage[top] == null || storage[top].isEmpty())) top--;
        for (int i = 0; i < COLUMNS; i++) {
            int x = i & 15, z = i >> 4;
            surface.biomes()[i] = extended == null ? (short) (vanilla[i] & 255) : extended[i];
            long previous = 0;
            int layer = -1, high = 0, low = 0, light = 0;
            for (int y = (top << 4) + 15; y >= 0; y--) {
                var section = storage[y >> 4];
                if (section == null) {
                    y &= ~15;
                    continue;
                }
                int id = EXTENDED_ID == null ? blockId(section.getBlockByExtId(x, y & 15, z))
                    : extendedId(section, x, y & 15, z);
                if (id <= 0) continue;
                long state = TerrainFrame.state(id, section.getExtBlockMetadata(x, y & 15, z));
                var above = y == 255 ? null : storage[(y + 1) >> 4];
                int brightness = above == null ? 0 : above.getExtBlocklightValue(x, (y + 1) & 15, z);
                if (previous != state || low != y + 1 || light != brightness) {
                    if (layer + 1 == MapSurface.MAX_LAYERS) break;
                    layer++;
                    high = y;
                    previous = state;
                    light = brightness;
                }
                low = y;
                surface.set(i, layer, state, high, low, light);
                var block = Block.getBlockById(id);
                if (block == null) break;
                var material = block.getMaterial();
                // Some modded grass blocks are opaque but treated as foliage; continue down to the underlying dirt so
                // plant-free maps still see the soil.
                if (material == Material.grass && block != Blocks.grass
                    && y > 0
                    && chunk.getBlock(x, y - 1, z) == Blocks.dirt) continue;
                if (material == Material.lava || material.isOpaque() && material != Material.leaves) break;
            }
            depth = Math.max(depth, layer + 1);
        }
        // Clear unused lower layers in the reused buffer so leftover water or foliage from a previous chunk does not
        // affect the fingerprint or encoded size.
        if (reuse != null) Arrays.fill(surface.layers(), depth, MapSurface.MAX_LAYERS, null);
        return surface;
    }

    // Holds off-thread section data scanned from a private, unloaded chunk created during stage-one Anvil loading.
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
        // Return a supplier bound to the source chunk so biomes and block registry entries are resolved later on the
        // server thread.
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
        // Reuse the staged sections only if sky settings match and every raw block ID is canonical; otherwise fall back
        // to normal server-thread capture.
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

    // Small direct-mapped cache for resolving raw block IDs (including aliases and missing IDs) or recording them
    // during off-thread staging.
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

    // Empty air sections can still carry block light or skylight shadows; allocate an array only if any cell differs
    // from uniform default lighting.
    private static long[] lighting(ExtendedBlockStorage source, boolean hasSky) {
        // Standard ExtendedBlockStorage with default dark blocklight and full skylight needs no per-voxel scan; custom
        // subclasses still use their getters.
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

    /**
     * Builds an immutable identity map of blocks to their numeric IDs on the server thread
     * so detached samplers do not have to query the live block registry.
     */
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
