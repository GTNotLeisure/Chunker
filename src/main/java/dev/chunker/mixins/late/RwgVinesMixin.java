package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import dev.chunker.integration.rwg.RwgRivers;
import dev.chunker.server.ChunkAccess;
import rwg2.support.EtFuturumCaveVines;
import rwg2.world.ChunkManagerRealistic;

@Mixin(value = EtFuturumCaveVines.class, remap = false)
public abstract class RwgVinesMixin {

    @Inject(method = "hasMountainChainNearby", at = @At("HEAD"), cancellable = true, require = 0)
    private static void chunker$skipDryColumns(ChunkManagerRealistic manager, int x, int z,
        CallbackInfoReturnable<Boolean> callback) {
        // Skip the mountain check on dry columns because a zero vine chance returns before any RNG call regardless of
        // nearby mountains.
        if (ChunkAccess.generating() && manager instanceof RwgRivers.Source source && source.chunker$dry(x, z))
            callback.setReturnValue(false);
    }

    @Redirect(
        method = "decorate",
        at = @At(value = "INVOKE", target = "Lrwg2/world/ChunkManagerRealistic;getRiverTunnelStrength(II)F"),
        require = 0)
    private float chunker$tunnel(ChunkManagerRealistic manager, int x, int z) {
        var field = ChunkAccess.generating() && manager instanceof RwgRivers.Source source
            ? source.chunker$riverField(x, z)
            : null;
        return field == null ? manager.getRiverTunnelStrength(x, z) : field.tunnel(x, z);
    }

    @Redirect(
        method = "decorate",
        at = @At(value = "INVOKE", target = "Lrwg2/world/ChunkManagerRealistic;getRiverJunctionStrength(II)F"),
        require = 0)
    private float chunker$junction(ChunkManagerRealistic manager, int x, int z) {
        var field = ChunkAccess.generating() && manager instanceof RwgRivers.Source source
            ? source.chunker$riverField(x, z)
            : null;
        return field == null ? manager.getRiverJunctionStrength(x, z) : field.junction(x, z);
    }
}
