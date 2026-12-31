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
import dev.chunker.terrain.TerrainPreparation;
import rwg2.util.ContinentalNoise;

@Mixin(value = ContinentalNoise.class, remap = false)
public abstract class RwgLandformMixin implements TerrainPreparation, RwgLandforms.Source {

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
    private RwgLandforms.Buffer chunker$buffer;

    @Inject(method = "<init>(J)V", at = @At("RETURN"), require = 0)
    private void chunker$settings(long seed, CallbackInfo callback) {
        if (getClass().equals(ContinentalNoise.class)) {
            chunker$geometry = Geometry.current();
            chunker$buffer = new RwgLandforms.Buffer(seed, chunker$geometry);
        }
    }

    @Override
    public RwgLandforms.Buffer chunker$landforms() {
        return chunker$buffer;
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
        if (chunker$buffer == null || !chunker$buffer.collecting() && !ChunkAccess.generating()) return local.get();
        // RWG checks exact coordinates on every access, so each chunk column slot needs its own mutable sample object.
        return chunker$buffer.column(local, x, z, chunker$landforms);
    }
}
