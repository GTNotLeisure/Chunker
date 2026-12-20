package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.TerrainFrame;
import rwg2.config.ContinentalConfig;
import rwg2.util.ContinentalNoise;
import rwg2.util.NoiseGeneratorWrapper;

@Mixin(value = ContinentalNoise.class, remap = false)
public abstract class RwgLandformMixin {

    @Shadow
    @Final
    private ThreadLocal<?> landformSamples;
    @Unique
    private Object[] chunker$columns;
    @Unique
    private int chunker$mode;
    @Unique
    private float chunker$volcanoChance;

    @Redirect(
        method = "sampleLandform",
        at = @At(value = "INVOKE", target = "Ljava/lang/ThreadLocal;get()Ljava/lang/Object;", ordinal = 0),
        require = 0)
    private Object chunker$sample(ThreadLocal<?> local, int x, int z) {
        if (local != landformSamples || !ChunkAccess.generating()) return local.get();
        int mode = (NoiseGeneratorWrapper.useOpenSimplex ? 1 : 0)
            | (ContinentalConfig.averageLandmarksPerTypeAndContinent > 0 ? 2 : 0)
            | (ContinentalConfig.perContinentTaintedLand && ContinentalConfig.averageTaintedLandPerContinent > 0 ? 4
                : 0);
        if (chunker$columns == null || mode != chunker$mode
            || chunker$volcanoChance != ContinentalConfig.largeIslandVolcanoChance) {
            chunker$columns = new Object[TerrainFrame.COLUMNS];
            chunker$mode = mode;
            chunker$volcanoChance = ContinentalConfig.largeIslandVolcanoChance;
        }
        // RWG validates full coordinates on every access. Each slot needs its own mutable sample.
        int index = (z & 15) * 16 + (x & 15);
        if (chunker$columns[index] == null) {
            local.remove();
            chunker$columns[index] = local.get();
            local.remove();
        }
        return chunker$columns[index];
    }
}
