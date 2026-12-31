package dev.chunker.api.worldgen;

import java.util.Arrays;
import java.util.Objects;

import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import dev.chunker.server.ChunkAccess;

/**
 * An immutable ordered list of candidate writes. A generator validates current blocks and invokes
 * native placement in its own Forge callback. Repeated writes to a cell retain their original order.
 */
public class BlockPlan {

    @FunctionalInterface
    public interface Visitor {

        void visit(int x, int y, int z, int blockId, int metadata);
    }

    private final int minX, minZ;
    private final long[] entries;
    private final SectionSnapshot[] inputs;

    private BlockPlan(Builder builder) {
        minX = builder.minX;
        minZ = builder.minZ;
        entries = Arrays.copyOf(builder.entries, builder.size);
        inputs = builder.inputs;
    }

    /**
     * Use immediately after a publication-bound claim, before the first live callback. No chunk loads.
     * A write-only plan has no captured evidence and always returns false. Recheck each placement in Forge.
     */
    public boolean matches(Chunk center) {
        if (inputs == null || center == null
            || !(center.worldObj instanceof WorldServer world)
            || !ChunkAccess.generatingIn(world)
            || world.getChunkProvider() != world.theChunkProviderServer
            || !center.isChunkLoaded) return false;
        int radius = inputs.length == 16 ? 0 : 1;
        if (center.xPosition != (minX >> 4) + radius || center.zPosition != (minZ >> 4) + radius) return false;
        var index = world.theChunkProviderServer.loadedChunkHashMap;
        if (index.getValueByKey(ChunkCoordIntPair.chunkXZ2Int(center.xPosition, center.zPosition)) != center)
            return false;
        for (var input : inputs) {
            if (input == null) continue;
            var value = index.getValueByKey(ChunkCoordIntPair.chunkXZ2Int(input.chunkX(), input.chunkZ()));
            if (!(value instanceof Chunk chunk) || chunk.worldObj != world
                || !chunk.isChunkLoaded
                || !input.matches(chunk)) return false;
        }
        return true;
    }

    public int size() {
        return entries.length;
    }

    public void forEach(Visitor visitor) {
        for (long entry : entries) {
            visitor.visit(
                minX + ((int) entry & 63),
                (int) (entry >>> 12) & 255,
                minZ + ((int) (entry >>> 6) & 63),
                (int) (entry >>> 20) & 0xffffff,
                (int) (entry >>> 44) & 65535);
        }
    }

    public static class Builder {

        private final int minX, minZ, width;
        private final SectionSnapshot[] inputs;
        private final int[][] latest;
        private long[] entries = new long[32];
        private int size;

        public Builder(ChunkStatus status, int chunkX, int chunkZ) {
            this(status, chunkX, chunkZ, null, false);
        }

        public Builder(ChunkStatus status, int chunkX, int chunkZ, SectionSnapshot... sections) {
            this(status, chunkX, chunkZ, Objects.requireNonNull(sections), true);
        }

        private Builder(ChunkStatus status, int chunkX, int chunkZ, SectionSnapshot[] sections, boolean readable) {
            int radius = status.writeRadius();
            if (radius < 0) throw new IllegalStateException("Read-only stage " + status);
            if (chunkX < -1_875_000 || chunkX >= 1_875_000 || chunkZ < -1_875_000 || chunkZ >= 1_875_000)
                throw new IllegalArgumentException("Outside the generation border");
            minX = Math.multiplyExact(Math.subtractExact(chunkX, radius), 16);
            minZ = Math.multiplyExact(Math.subtractExact(chunkZ, radius), 16);
            width = (2 * radius + 1) * 16;
            if (!readable) {
                inputs = null;
                latest = null;
                return;
            }
            if (sections.length == 0) throw new IllegalArgumentException("No captured sections");
            int side = width >> 4;
            inputs = new SectionSnapshot[side * side * 16];
            latest = new int[inputs.length][];
            for (var section : sections) {
                int x = section.chunkX() - (minX >> 4), z = section.chunkZ() - (minZ >> 4);
                if (x < 0 || x >= side || z < 0 || z >= side)
                    throw new IllegalArgumentException("Outside write region");
                int slot = (z * side + x) * 16 + section.layer();
                if (inputs[slot] != null) throw new IllegalArgumentException("Duplicate section");
                inputs[slot] = section;
            }
        }

        private int section(int x, int y, int z) {
            if (x < -30_000_000 || x >= 30_000_000
                || z < -30_000_000
                || z >= 30_000_000
                || (y & ~255) != 0
                || x < minX
                || x - minX >= width
                || z < minZ
                || z - minZ >= width) return -1;
            return (((z - minZ) >> 4) * (width >> 4) + ((x - minX) >> 4)) * 16 + (y >> 4);
        }

        private static int local(int x, int y, int z) {
            return (y & 15) << 8 | (z & 15) << 4 | x & 15;
        }

        private long state(int x, int y, int z) {
            int slot = section(x, y, z);
            if (inputs == null || slot < 0 || inputs[slot] == null)
                throw new IndexOutOfBoundsException("Uncaptured cell");
            var indices = latest[slot];
            int index = indices == null ? 0 : indices[local(x, y, z)];
            if (index != 0) return entries[index - 1] >>> 20;
            var input = inputs[slot];
            return input.blockId(x & 15, y & 15, z & 15) | (long) input.metadata(x & 15, y & 15, z & 15) << 24;
        }

        public int blockId(int x, int y, int z) {
            return (int) state(x, y, z) & 0xffffff;
        }

        public int metadata(int x, int y, int z) {
            return (int) (state(x, y, z) >>> 24);
        }

        /** Absolute block coordinates. A rejected write never changes the buffer. */
        public boolean setBlock(int x, int y, int z, int blockId, int metadata) {
            int slot = section(x, y, z);
            if (slot < 0 || inputs != null && inputs[slot] == null) return false;
            if ((blockId & ~0xffffff) != 0 || (metadata & ~65535) != 0)
                throw new IllegalArgumentException("Unrepresentable block state");
            if (size == entries.length) entries = Arrays.copyOf(entries, Math.multiplyExact(size, 2));
            entries[size++] = (x - minX) | (z - minZ) << 6 | y << 12 | (long) blockId << 20 | (long) metadata << 44;
            if (latest != null) {
                if (latest[slot] == null) latest[slot] = new int[4096];
                latest[slot][local(x, y, z)] = size;
            }
            return true;
        }

        public BlockPlan build() {
            return new BlockPlan(this);
        }
    }
}
