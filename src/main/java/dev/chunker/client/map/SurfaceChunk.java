package dev.chunker.client.map;

import net.minecraft.block.Block;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.util.ForgeDirection;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;
import dev.chunker.terrain.TerrainFrame;

public class SurfaceChunk extends Chunk {

    private final MapSurface surface;
    private final int topSegment;
    private final IBlockAccess access = new Colors();

    public SurfaceChunk(WorldClient world, ChunkPos pos, MapSurface surface) {
        super(world, pos.x(), pos.z());
        this.surface = surface;
        int top = 0;
        for (int i = 0; i < TerrainFrame.COLUMNS; i++) {
            int height = surface.height(i);
            heightMap[i] = surface.layers()[0][i] == 0 ? 0 : height + 1;
            top = Math.max(top, height);
        }
        topSegment = top & ~15;
    }

    public MapSurface surface() {
        return surface;
    }

    public IBlockAccess access() {
        return access;
    }

    private static int index(int x, int z) {
        return (z & 15) << 4 | (x & 15);
    }

    @Override
    public int getTopFilledSegment() {
        return topSegment;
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
        return biome(x, z);
    }

    private BiomeGenBase biome(int x, int z) {
        int id = surface.biome(index(x, z));
        var registry = BiomeGenBase.getBiomeGenArray();
        return id < registry.length && registry[id] != null ? registry[id] : BiomeGenBase.plains;
    }

    // Chunk and IBlockAccess have different coordinate spaces and SRG names for getBlock and getBlockMetadata.
    private class Colors implements IBlockAccess {

        @Override
        public Block getBlock(int x, int y, int z) {
            return isAtLocation(x >> 4, z >> 4) ? SurfaceChunk.this.getBlock(x, y, z) : Blocks.air;
        }

        @Override
        public int getBlockMetadata(int x, int y, int z) {
            return isAtLocation(x >> 4, z >> 4) ? SurfaceChunk.this.getBlockMetadata(x, y, z) : 0;
        }

        @Override
        public BiomeGenBase getBiomeGenForCoords(int x, int z) {
            int localX = Math.max(0, Math.min(15, x - (xPosition << 4)));
            int localZ = Math.max(0, Math.min(15, z - (zPosition << 4)));
            return biome(localX, localZ);
        }

        @Override
        public TileEntity getTileEntity(int x, int y, int z) {
            return null;
        }

        @Override
        public int getLightBrightnessForSkyBlocks(int x, int y, int z, int minimum) {
            int light = isAtLocation(x >> 4, z >> 4) ? surface.light(index(x, z), y) : 0;
            return (worldObj.provider.hasNoSky ? 0 : 15 << 20) | (Math.max(light, minimum) << 4);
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
            if (!isAtLocation(x >> 4, z >> 4)) return fallback;
            return getBlock(x, y, z).isSideSolid(this, x, y, z, side);
        }
    }
}
