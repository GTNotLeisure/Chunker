package dev.chunker.mixins.late;

import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import rwg2.util.PoissonPointNoise;

@Mixin(value = PoissonPointNoise.class, remap = false)
public abstract class RwgRegionMixin {

    @Unique
    private Long chunker$cell;

    @Unique
    private Object chunker$region;

    @Redirect(
        method = "region",
        at = @At(value = "INVOKE", target = "Ljava/lang/Long;valueOf(J)Ljava/lang/Long;"),
        require = 0)
    private Long chunker$key(long key) {
        if (chunker$cell == null || chunker$cell != key) {
            chunker$cell = key;
            chunker$region = null;
        }
        return chunker$cell;
    }

    // RWG evicts on insertion, so repeated reads of the same key cannot change FIFO order.
    @Redirect(
        method = "region",
        at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"),
        require = 0)
    private Object chunker$lookup(Map<?, ?> regions, Object key) {
        if (key != chunker$cell) return regions.get(key);
        if (chunker$region == null) chunker$region = regions.get(key);
        return chunker$region;
    }
}
