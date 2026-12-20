package dev.chunker.mixins.late;

import java.util.concurrent.Executor;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import dev.chunker.integration.rwg.RwgLandforms;
import dev.chunker.integration.rwg.RwgLandforms.Geometry;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.TerrainFrame;
import dev.chunker.terrain.TerrainPreparation;
import rwg2.config.ContinentalConfig;
import rwg2.util.ContinentalNoise;
import rwg2.util.NoiseGeneratorWrapper;

@Mixin(value = ContinentalNoise.class, remap = false)
public abstract class RwgLandformMixin implements TerrainPreparation {

    @Shadow
    @Final
    private long seed;
    @Unique
    private Geometry chunker$geometry;
    @Unique
    private RwgLandforms chunker$landforms;

    @Shadow
    @Final
    private ThreadLocal<?> landformSamples;
    @Unique
    private Object[] chunker$columns;
    @Unique
    private int chunker$mode;
    @Unique
    private float chunker$volcanoChance;

    @Inject(method = "<init>(J)V", at = @At("RETURN"), require = 0)
    private void chunker$settings(long seed, CallbackInfo callback) {
        if (getClass().equals(ContinentalNoise.class)) chunker$geometry = Geometry.current();
    }

    @Override
    public void prepareTerrain(int chunkX, int chunkZ, Executor executor) {
        if (chunker$geometry == null) return;
        if (chunker$landforms == null) {
            if (!chunker$geometry.equals(Geometry.current())) return;
            chunker$landforms = new RwgLandforms(seed, chunker$geometry);
        }
        chunker$landforms.prepare(chunkX, chunkZ, executor);
    }

    @Redirect(
        method = "sampleLandform",
        at = @At(value = "INVOKE", target = "Ljava/lang/ThreadLocal;get()Ljava/lang/Object;", ordinal = 0),
        require = 0)
    private Object chunker$sample(ThreadLocal<?> local, int x, int z) {
        if (local != landformSamples) return local.get();
        if ((Object) this instanceof RwgLandforms detached) return detached.column(local, x, z);
        if (!ChunkAccess.generating()) return local.get();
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
        // RWG checks exact coordinates on every access, so each chunk column slot needs its own mutable sample object.
        if (chunker$landforms != null) chunker$columns = chunker$landforms.take(x, z, chunker$columns);
        return RwgLandforms.column(chunker$columns, local, x, z);
    }
}
