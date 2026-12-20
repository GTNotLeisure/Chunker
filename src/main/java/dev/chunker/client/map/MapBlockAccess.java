package dev.chunker.client.map;

import java.util.Arrays;
import java.util.LinkedHashMap;

import net.minecraft.block.Block;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.util.ForgeDirection;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;
import dev.chunker.terrain.TerrainFrame;
import journeymap.client.data.DataCache;
import journeymap.client.model.BlockMD;
import journeymap.client.model.ChunkMD;

public class MapBlockAccess implements IBlockAccess {

    private static final ThreadLocal<MapBlockAccess> CURRENT = new ThreadLocal<>();
    private static final int RECENT_CHUNKS = 64;
    private final LinkedHashMap<Long, Samples> recent = new LinkedHashMap<>();
    private final ChunkMD[] nearby = new ChunkMD[9];
    private final Samples[] neighbors = new Samples[9];
    private Snapshot chunk;

    private record Samples(short[] biomes, short[] heights) {}

    public static MapBlockAccess current() {
        return CURRENT.get();
    }

    public ChunkMD begin(WorldClient world, ChunkPos pos, MapSurface surface) {
        // Look up neighboring chunks before acquiring the render lock because JourneyMap may invalidate render caches
        // during lookups.
        var cache = DataCache.instance();
        var cached = cache.getCachedChunkCoordinates();
        for (int i = 0; i < nearby.length; i++) {
            if (i == 4) continue;
            int x = pos.x() + i % 3 - 1, z = pos.z() + i / 3 - 1;
            neighbors[i] = recent.get(ChunkPos.key(x, z));
            if (neighbors[i] != null || !cached.contains(new ChunkCoordIntPair(x, z))) continue;
            var neighbor = cache.getChunkMD(ChunkCoordIntPair.chunkXZ2Int(x, z));
            if (neighbor == null) continue;
            try {
                var loaded = neighbor.getChunk();
                if (loaded.worldObj == world && loaded.isChunkLoaded && loaded.isAtLocation(x, z))
                    nearby[i] = new ChunkMD(loaded, true);
            } catch (ChunkMD.ChunkMissingException ignored) {
                // Ignore unloaded neighbors because JourneyMap's chunk cache holds weak references.
            }
        }
        chunk = new Snapshot(world, pos, surface);
        var metadata = new Metadata(chunk, this);
        CURRENT.set(this);
        return metadata;
    }

    public void end() {
        CURRENT.remove();
        Arrays.fill(nearby, null);
        Arrays.fill(neighbors, null);
        chunk = null;
    }

    public ChunkMD adjacent(int dx, int dz) {
        if (dx < -1 || dx > 1 || dz < -1 || dz > 1) return null;
        return nearby[(dz + 1) * 3 + dx + 1];
    }

    // JourneyMap computes shading using north and west neighbors; cache recent biome and height samples without holding
    // chunk or world references.
    public void remember(Integer[][] heights) {
        var values = new short[TerrainFrame.COLUMNS];
        for (int i = 0; i < values.length; i++) {
            var height = heights[i & 15][i >> 4];
            if (height == null) return;
            values[i] = height.shortValue();
        }
        recent.put(ChunkPos.key(chunk.xPosition, chunk.zPosition), new Samples(chunk.surface.biomes(), values));
        if (recent.size() > RECENT_CHUNKS) recent.remove(
            recent.keySet()
                .iterator()
                .next());
    }

    public int adjacentHeight(int x, int z, int fallback) {
        var samples = neighbor(x >> 4, z >> 4);
        return samples == null ? fallback : samples.heights()[index(x, z)];
    }

    private Samples neighbor(int dx, int dz) {
        if (dx < -1 || dx > 1 || dz < -1 || dz > 1) return null;
        return neighbors[(dz + 1) * 3 + dx + 1];
    }

    public int minimumHeight(int x, int z) {
        int i = index(x, z);
        int bottom = 0;
        for (var layer : chunk.surface.layers()) {
            if (layer == null || layer[i] == 0) break;
            bottom = TerrainFrame.minY(layer[i]);
        }
        return bottom;
    }

    private static int index(int x, int z) {
        return (z & 15) << 4 | (x & 15);
    }

    private static BiomeGenBase biome(int id) {
        var registry = BiomeGenBase.getBiomeGenArray();
        return id < registry.length && registry[id] != null ? registry[id] : BiomeGenBase.plains;
    }

    @Override
    public BiomeGenBase getBiomeGenForCoords(int x, int z) {
        if (chunk.isAtLocation(x >> 4, z >> 4)) return biome(chunk.surface.biome(index(x, z)));
        var neighbor = neighbor((x >> 4) - chunk.xPosition, (z >> 4) - chunk.zPosition);
        if (neighbor != null) return biome(neighbor.biomes()[index(x, z)] & 65535);
        var loaded = adjacent((x >> 4) - chunk.xPosition, (z >> 4) - chunk.zPosition);
        if (loaded != null) return loaded.getChunk()
            .getBiomeGenForWorldCoords(x & 15, z & 15, chunk.worldObj.getWorldChunkManager());
        // Biome color blending can sample across chunk borders before the neighboring chunk arrives, so clamp to the
        // edge.
        int localX = Math.max(0, Math.min(15, x - (chunk.xPosition << 4)));
        int localZ = Math.max(0, Math.min(15, z - (chunk.zPosition << 4)));
        return biome(chunk.surface.biome(index(localX, localZ)));
    }

    @Override
    public Block getBlock(int x, int y, int z) {
        return chunk.isAtLocation(x >> 4, z >> 4) ? chunk.getBlock(x & 15, y, z & 15) : Blocks.air;
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        return chunk.isAtLocation(x >> 4, z >> 4) ? chunk.getBlockMetadata(x & 15, y, z & 15) : 0;
    }

    @Override
    public TileEntity getTileEntity(int x, int y, int z) {
        return null;
    }

    @Override
    public int getLightBrightnessForSkyBlocks(int x, int y, int z, int minimum) {
        int light = chunk.isAtLocation(x >> 4, z >> 4) ? chunk.surface.light(index(x, z), y) : 0;
        return (chunk.worldObj.provider.hasNoSky ? 0 : 15 << 20) | (Math.max(light, minimum) << 4);
    }

    @Override
    public int isBlockProvidingPowerTo(int x, int y, int z, int side) {
        return 0;
    }

    @Override
    public boolean isAirBlock(int x, int y, int z) {
        return getBlock(x, y, z).isAir(this, x, y, z);
    }

    @Override
    public int getHeight() {
        return 256;
    }

    @Override
    public boolean extendedLevelsInChunkCache() {
        return false;
    }

    @Override
    public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean fallback) {
        if (!chunk.isAtLocation(x >> 4, z >> 4)) return fallback;
        return getBlock(x, y, z).isSideSolid(this, x, y, z, side);
    }

    private static class Metadata extends ChunkMD {

        private final MapBlockAccess access;

        private Metadata(Snapshot chunk, MapBlockAccess access) {
            super(chunk, true);
            this.access = access;
        }

        @Override
        public int getLightOpacity(BlockMD material, int x, int y, int z) {
            return material.getBlock()
                .getLightOpacity(access, toWorldX(x), y, toWorldZ(z));
        }
    }

    private static class Snapshot extends Chunk {

        private final MapSurface surface;

        private Snapshot(WorldClient world, ChunkPos pos, MapSurface surface) {
            super(world, pos.x(), pos.z());
            this.surface = surface;
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            long state = surface.state(index(x, z), y);
            if (state == 0) return Blocks.air;
            var block = Block.getBlockById(TerrainFrame.id(state));
            return block == null ? Blocks.air : block;
        }

        @Override
        public int getBlockMetadata(int x, int y, int z) {
            return TerrainFrame.meta(surface.state(index(x, z), y));
        }

        @Override
        public int getPrecipitationHeight(int x, int z) {
            int i = index(x, z);
            if (precipitationHeightMap[i] != -999) return precipitationHeightMap[i];
            int top = surface.height(i);
            for (int y = top; y > 0; y--) {
                var material = getBlock(x, y, z).getMaterial();
                if (material.blocksMovement() || material.isLiquid()) return precipitationHeightMap[i] = y + 1;
            }
            return precipitationHeightMap[i] = top;
        }

        @Override
        public int getSavedLightValue(EnumSkyBlock kind, int x, int y, int z) {
            if (kind == EnumSkyBlock.Sky) return worldObj.provider.hasNoSky ? 0 : 15;
            return surface.light(index(x, z), y);
        }

        @Override
        public BiomeGenBase getBiomeGenForWorldCoords(int x, int z, WorldChunkManager manager) {
            return biome(surface.biome(index(x, z)));
        }
    }
}
