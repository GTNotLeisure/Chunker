package dev.chunker.client;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import dev.chunker.terrain.TerrainFrame;

public class TerrainChunk extends Chunk {

    private final int[] biomes;
    private final int captureMask;

    public TerrainChunk(World world, TerrainFrame frame) {
        this(world, frame, 0xFFFF);
    }

    public TerrainChunk(World world, TerrainFrame frame, int captureMask) {
        super(
            world,
            frame.pos()
                .x(),
            frame.pos()
                .z());
        biomes = frame.biomes();
        this.captureMask = captureMask;
        boolean sky = !world.provider.hasNoSky;
        if (frame.surface() != null) fillColumns(frame.surface(), sky);
        else fillSections(frame.sections(), sky);
        if (frame.details() != null) fillDetails(frame.details(), sky);
    }

    public int captureMask() {
        return captureMask;
    }

    @Override
    public int getSavedLightValue(EnumSkyBlock kind, int x, int y, int z) {
        // Detached terrain snapshots carry their own lighting, so avoid triggering lighting updates in the live world.
        boolean sky = kind == EnumSkyBlock.Sky;
        if (y < 0 || sky && worldObj.provider.hasNoSky) return 0;
        if (y >= 256) return sky ? 15 : 0;
        var storage = getBlockStorageArray()[y >> 4];
        if (storage == null) return sky && canBlockSeeTheSky(x, y, z) ? 15 : 0;
        return sky ? storage.getExtSkylightValue(x, y & 15, z) : storage.getExtBlocklightValue(x, y & 15, z);
    }

    @Override
    public BiomeGenBase getBiomeGenForWorldCoords(int x, int z, WorldChunkManager manager) {
        var registry = BiomeGenBase.getBiomeGenArray();
        int id = biomes[(z & 15) * 16 + (x & 15)];
        if (id < 0 || id >= registry.length || registry[id] == null) return BiomeGenBase.plains;
        return registry[id];
    }

    private static Block resolve(long state) {
        int id = TerrainFrame.id(state);
        if (id == 0) return Blocks.air;
        Block block = Block.getBlockById(id);
        return block == null ? Blocks.air : block;
    }

    /**
     * Adapts a packed voxel section to ExtendedBlockStorage so Roxy can read detached block,
     * metadata, and light data through standard chunk getters.
     */
    private static class PackedSection extends ExtendedBlockStorage {

        private final long[] cells;

        private PackedSection(int base, boolean sky, long[] cells) {
            super(base, sky);
            this.cells = cells;
        }

        private long cell(int x, int y, int z) {
            return cells[y << 8 | z << 4 | x];
        }

        @Override
        public boolean isEmpty() {
            // Always report non-empty because a section can still contain nonuniform lighting without solid blocks.
            return false;
        }

        @Override
        public Block getBlockByExtId(int x, int y, int z) {
            return resolve(cell(x, y, z) >>> 8);
        }

        @Override
        public int getExtBlockMetadata(int x, int y, int z) {
            return TerrainFrame.meta(cell(x, y, z) >>> 8);
        }

        @Override
        public int getExtSkylightValue(int x, int y, int z) {
            return (int) (cell(x, y, z) >>> 4) & 15;
        }

        @Override
        public int getExtBlocklightValue(int x, int y, int z) {
            return (int) cell(x, y, z) & 15;
        }
    }

    private void fillSections(long[][] sections, boolean sky) {
        var storage = getBlockStorageArray();
        int remaining = TerrainFrame.COLUMNS;
        for (int sy = sections.length - 1; sy >= 0; sy--) {
            var cells = sections[sy];
            if (cells == null) continue;
            storage[sy] = new PackedSection(sy << 4, sky, cells);
            for (int n = cells.length - 1; remaining > 0 && n >= 0; n--) {
                if (heightMap[n & 255] != 0 || (cells[n] >>> 8) == 0) continue;
                heightMap[n & 255] = (sy << 4) + (n >>> 8) + 1;
                remaining--;
            }
        }
    }

    private void fillColumns(long[] columns, boolean sky) {
        var storage = getBlockStorageArray();
        int maxHeight = -1;
        for (long column : columns) {
            maxHeight = Math.max(maxHeight, Math.max((int) (column >>> 9) & 511, (int) column & 511) - 1);
        }
        for (int sy = 0; sy <= maxHeight >> 4; sy++) storage[sy] = new ExtendedBlockStorage(sy << 4, sky);
        for (int i = 0; i < columns.length; i++) {
            int x = i & 15, z = i >> 4;
            int height = ((int) (columns[i] >>> 9) & 511) - 1;
            int water = ((int) columns[i] & 511) - 1;
            heightMap[i] = Math.max(height, water) + 1;
            long state = columns[i] >>> 18;
            Block surface = resolve(state);
            for (int y = 0; y <= (maxHeight | 15); y++) {
                var target = storage[y >>> 4];
                int local = y & 15;
                if (y <= height) {
                    target.func_150818_a(x, local, z, y == height ? surface : Blocks.stone);
                    if (y == height) target.setExtBlockMetadata(x, local, z, TerrainFrame.meta(state));
                } else {
                    if (y <= water) target.func_150818_a(x, local, z, Blocks.water);
                    if (sky) target.setExtSkylightValue(x, local, z, Math.max(0, 15 - Math.max(0, water - y + 1) * 3));
                }
            }
        }
    }

    private void fillDetails(long[] details, boolean sky) {
        var storage = getBlockStorageArray();
        for (long span : details) {
            int column = (int) span & 255;
            int x = column & 15, z = column >> 4;
            long state = span >>> 24;
            var block = resolve(state);
            int maxY = TerrainFrame.maxY(span);
            heightMap[column] = Math.max(heightMap[column], maxY + 1);
            for (int y = TerrainFrame.minY(span); y <= maxY; y++) {
                int sy = y >> 4;
                var target = storage[sy];
                if (target == null) {
                    target = new ExtendedBlockStorage(sy << 4, sky);
                    storage[sy] = target;
                    if (sky) {
                        for (int n = 0; n < TerrainFrame.CELLS; n++)
                            target.setExtSkylightValue(n & 15, n >>> 8, (n >>> 4) & 15, 15);
                    }
                }
                target.func_150818_a(x, y & 15, z, block);
                target.setExtBlockMetadata(x, y & 15, z, TerrainFrame.meta(state));
            }
        }
    }
}
