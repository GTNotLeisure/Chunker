package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import dev.chunker.integration.rwg.RwgRivers;
import dev.chunker.server.ChunkAccess;
import rwg2.world.ChunkManagerRealistic;

@Pseudo
@Mixin(targets = "rwg2.support.RiverJunctionLandmark", remap = false)
public abstract class RiverLandmarkMixin {

    // Only the first aligned 8x8 search fits the field. Peak searches can leave the chunk.
    @Inject(method = "findPeak", at = @At("HEAD"), cancellable = true, require = 0)
    private static void chunker$peak(ChunkManagerRealistic manager, int x, int z,
        CallbackInfoReturnable<int[]> result) {
        if (((x | z) & 15) != 0 || !ChunkAccess.generating() || !(manager instanceof RwgRivers.Source source)) return;
        var field = source.chunker$riverField(x, z);
        if (field != null && !field.mayHavePeak()) result.setReturnValue(null);
    }
}
