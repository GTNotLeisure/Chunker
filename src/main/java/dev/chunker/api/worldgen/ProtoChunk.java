package dev.chunker.api.worldgen;

import java.util.Arrays;
import java.util.HashMap;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.IChunkProvider;

/**
 * Detached section storage for a terrain provider. Coordinates are local X/Z and absolute Y.
 * Only primitive data crosses the worker boundary. Zero is air and a negative biome is unspecified.
 */
public class ProtoChunk {

    private final int chunkX, chunkZ;
    private final int[] biomes;
    private final long[][] sections;

    private ProtoChunk(Builder builder) {
        chunkX = builder.chunkX;
        chunkZ = builder.chunkZ;
        biomes = builder.biomes;
        sections = builder.sections;
    }

    public int chunkX() {
        return chunkX;
    }

    public int chunkZ() {
        return chunkZ;
    }

    private static int column(int x, int z) {
        if (((x | z) & ~15) != 0) throw new IndexOutOfBoundsException("Invalid column");
        return z << 4 | x;
    }

    public int biome(int x, int z) {
        return biomes[column(x, z)];
    }

    private long state(int x, int y, int z) {
        if ((y & ~255) != 0) throw new IndexOutOfBoundsException(y);
        int index = (y & 15) << 8 | column(x, z);
        var section = sections[y >> 4];
        return section == null ? 0 : section[index];
    }

    public int blockId(int x, int y, int z) {
        return (int) (state(x, y, z) >>> 16);
    }

    public int metadata(int x, int y, int z) {
        return (int) state(x, y, z) & 65535;
    }

    /** Compile the sealed chunk on a worker for a provider using Forge's Block[] and byte[] constructor. */
    public Columns columns() {
        return new Columns(chunkX, chunkZ, biomes, sections);
    }

    /**
     * An immutable, registry-independent palette and runs in Forge X/Z/Y order, including air.
     * Biomes retain their separate Z/X layout. The source sections can be released after packing.
     */
    public static class Columns {

        private static final int CELLS = 65536;
        private final int chunkX, chunkZ;
        private final int[] biomes, palette;
        private final long[] runs;
        private final boolean vanillaMetadata;

        private Columns(int chunkX, int chunkZ, int[] biomes, long[][] sections) {
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.biomes = biomes;
            var indices = new HashMap<Integer, Integer>();
            long[] packed = new long[1024];
            int count = 0, offset = 0;
            long previous = -1, usedBits = 0;
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    int column = z << 4 | x;
                    for (var section : sections) {
                        int stride = section == null ? 16 : 1;
                        for (int y = 0; y < 16; y += stride) {
                            long state = section == null ? 0 : section[y << 8 | column];
                            if (previous != state) {
                                if (count == packed.length) packed = Arrays.copyOf(packed, count * 2);
                                int id = (int) (state >>> 16);
                                int index = indices.computeIfAbsent(id, ignored -> indices.size());
                                // First cell, unsigned metadata and palette index each fit in sixteen bits.
                                packed[count++] = (long) index << 32 | (state & 65535) << 16 | offset;
                                usedBits |= state;
                                previous = state;
                            }
                            offset += stride;
                        }
                    }
                }
            }
            runs = Arrays.copyOf(packed, count);
            vanillaMetadata = (usedBits & 0xfff0) == 0;
            palette = new int[indices.size()];
            indices.forEach((id, index) -> palette[index] = id);
        }

        /**
         * Claim a provider root at its original terrain fill call. A miss, unsupported state or
         * invalid destination leaves all three buffers unchanged. Fall back in place on false.
         * The caller owns events, structures, biome conversion, lighting and native publication.
         */
        public static boolean take(GenerationStep<Columns> step, World world, IChunkProvider generator, int chunkX,
            int chunkZ, Block[] blocks, byte[] metadata, int[] biomes) {
            if (!step.providerOnly() || step.status() != ChunkStatus.TERRAIN
                || blocks == null
                || blocks.getClass() != Block[].class
                || blocks.length != CELLS
                || metadata == null
                || metadata.length != CELLS
                || biomes == null
                || biomes.length != 256) return false;
            var columns = step.take(world, generator, chunkX, chunkZ)
                .orElse(null);
            return columns != null && columns.chunkX == chunkX
                && columns.chunkZ == chunkZ
                && columns.copy(blocks, metadata, biomes);
        }

        private boolean copy(Block[] blocks, byte[] metadata, int[] targetBiomes) {
            // Never truncate extended metadata or accept an unmapped ID that resolves to default air.
            if (!vanillaMetadata) return false;
            var resolved = new Block[palette.length];
            for (int i = 0; i < palette.length; i++) {
                var block = Block.getBlockById(palette[i]);
                if (block == null || Block.getIdFromBlock(block) != palette[i]
                    || (palette[i] == 0) != (block == Blocks.air)) return false;
                resolved[i] = block;
            }
            for (int i = 0; i < runs.length; i++) {
                long run = runs[i];
                int from = (int) run & 65535;
                int to = i + 1 == runs.length ? CELLS : (int) runs[i + 1] & 65535;
                Arrays.fill(blocks, from, to, resolved[(int) (run >>> 32)]);
                Arrays.fill(metadata, from, to, (byte) (run >>> 16));
            }
            System.arraycopy(biomes, 0, targetBiomes, 0, biomes.length);
            return true;
        }
    }

    /** Preserve the column order of the Forge chunk constructor for native callbacks. */
    public void forEachBlock(BlockPlan.Visitor visitor) {
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int layer = 0; layer < sections.length; layer++) {
                    var section = sections[layer];
                    if (section == null) continue;
                    for (int y = 0; y < 16; y++) {
                        long value = section[y << 8 | z << 4 | x];
                        if (value != 0) visitor.visit(
                            (chunkX << 4) + x,
                            (layer << 4) + y,
                            (chunkZ << 4) + z,
                            (int) (value >>> 16),
                            (int) value & 65535);
                    }
                }
            }
        }
    }

    public static class Builder {

        private final int chunkX, chunkZ;
        private final int[] biomes = new int[256];
        private long[][] sections = new long[16][];

        public Builder(WorldGenRegion region) {
            if (region.pyramid() != ChunkPyramid.GENERATION || region.status() != ChunkStatus.TERRAIN)
                throw new IllegalStateException("Expected terrain generation");
            chunkX = region.chunkX();
            chunkZ = region.chunkZ();
            Arrays.fill(biomes, -1);
        }

        public void setBiome(int x, int z, int biome) {
            checkOpen();
            if (biome < 0) throw new IllegalArgumentException("Negative biome ID");
            biomes[column(x, z)] = biome;
        }

        public void setBlock(int x, int y, int z, int blockId, int metadata) {
            checkOpen();
            if ((y & ~255) != 0) throw new IndexOutOfBoundsException(y);
            if ((blockId & ~0xffffff) != 0 || (metadata & ~65535) != 0)
                throw new IllegalArgumentException("Unrepresentable block state");
            int index = (y & 15) << 8 | column(x, z);
            var section = sections[y >> 4];
            if (section == null) {
                if (blockId == 0 && metadata == 0) return;
                sections[y >> 4] = section = new long[4096];
            }
            section[index] = (long) blockId << 16 | metadata;
        }

        private void checkOpen() {
            if (sections == null) throw new IllegalStateException("Terrain already published");
        }

        /** Transfer ownership instead of copying up to sixteen full sections. */
        public ProtoChunk build() {
            checkOpen();
            var result = new ProtoChunk(this);
            sections = null;
            return result;
        }
    }
}
