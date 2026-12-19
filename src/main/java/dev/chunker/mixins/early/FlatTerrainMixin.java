package dev.chunker.mixins.early;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.gen.ChunkProviderFlat;
import net.minecraft.world.gen.FlatGeneratorInfo;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.PreviewSource;
import dev.chunker.terrain.Snapshots;
import dev.chunker.terrain.TerrainFrame;

@Mixin(ChunkProviderFlat.class)
public abstract class FlatTerrainMixin implements PreviewSource {

    @Shadow
    @Final
    private Block[] cachedBlockIDs;
    @Shadow
    @Final
    private byte[] cachedBlockMetadata;
    @Shadow
    @Final
    private FlatGeneratorInfo flatWorldGenInfo;

    @Override
    public TerrainFrame sample(int dimension, ChunkPos pos) {
        int[] biomes = new int[TerrainFrame.COLUMNS];
        Arrays.fill(biomes, flatWorldGenInfo.getBiome());
        long[][] layers = new long[TerrainFrame.SECTIONS][];
        int highest = cachedBlockIDs.length - 1;
        while (highest >= 0 && (cachedBlockIDs[highest] == null || cachedBlockIDs[highest] == Blocks.air)) highest--;
        for (int y = 0; y < (highest / 16 + 1) * 16; y++) {
            var block = cachedBlockIDs[y];
            long state = block == null ? 0 : Snapshots.material(block, cachedBlockMetadata[y] & 255);
            int start = (y & 15) * TerrainFrame.COLUMNS;
            if (start == 0) layers[y >> 4] = new long[TerrainFrame.CELLS];
            Arrays.fill(
                layers[y >> 4],
                start,
                start + TerrainFrame.COLUMNS,
                TerrainFrame.voxel(state, y > highest ? 15 : 0, 0));
        }
        return new TerrainFrame(dimension, pos, biomes, null, layers);
    }
}
