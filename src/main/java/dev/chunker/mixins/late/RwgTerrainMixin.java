package dev.chunker.mixins.late;

import net.minecraft.block.Block;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.integration.rwg.RwgColumns;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.TerrainFrame;
import rwg2.biomes.realistic.RealisticBiomeBase;
import rwg2.world.ChunkGeneratorRealistic;
import rwg2.world.ChunkManagerRealistic;

@Mixin(value = ChunkGeneratorRealistic.class, remap = false)
public abstract class RwgTerrainMixin {

    // Keep RWG's noise pass and all its side effects. Only replace the final column writes.
    @Inject(
        method = "generateTerrain",
        at = @At(
            value = "INVOKE_ASSIGN",
            target = "Lrwg2/world/ChunkGeneratorRealistic;getNewNoise(Lrwg2/world/ChunkManagerRealistic;II[Lrwg2/biomes/realistic/RealisticBiomeBase;)[F"),
        cancellable = true,
        require = 0)
    private void chunker$fillColumns(ChunkManagerRealistic manager, int x, int z, Block[] blocks, byte[] metadata,
        RealisticBiomeBase[] biomes, CallbackInfo callback, @Local float[] heights) {
        if (!ChunkAccess.generating()) return;
        for (int i = 0; i < TerrainFrame.COLUMNS; i++) RwgColumns.fill(blocks, i, heights[i]);
        callback.cancel();
    }
}
