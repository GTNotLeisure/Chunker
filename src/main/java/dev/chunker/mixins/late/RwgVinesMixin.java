package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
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
        // A zero chance returns before the first random draw, regardless of nearby mountains.
        if (ChunkAccess.generating() && manager instanceof RwgRivers.Source source && source.chunker$dry(x, z))
            callback.setReturnValue(false);
    }
}
