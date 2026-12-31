package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.integration.rwg.RwgRivers;
import dev.chunker.integration.rwg.RwgTerrain;
import dev.chunker.server.ChunkAccess;
import rwg2.world.ChunkGeneratorRealistic;
import rwg2.world.ChunkManagerRealistic;

@Mixin(value = ChunkGeneratorRealistic.class, remap = false)
public abstract class RiverStrengthMixin {

    @Unique
    private static RwgRivers.Field chunker$strengths(ChunkManagerRealistic manager, int x, int z) {
        if (!ChunkAccess.generating() || manager.getClass() != ChunkManagerRealistic.class) return null;
        if (manager instanceof RwgRivers.Source source) return source.chunker$riverField(x, z);
        var terrain = manager instanceof RwgTerrain.Source source ? source.chunker$terrain() : null;
        return terrain == null ? null : terrain.rivers(x, z);
    }

    @Redirect(
        method = "carveMountainChainRivers",
        at = @At(value = "INVOKE", target = "Lrwg2/world/ChunkManagerRealistic;getRiverTunnelStrength(II)F"),
        require = 0)
    private float chunker$tunnel(ChunkManagerRealistic manager, int x, int z) {
        var field = chunker$strengths(manager, x, z);
        return field == null ? manager.getRiverTunnelStrength(x, z) : field.tunnel(x, z);
    }

    @Redirect(
        method = "carveMountainChainRivers",
        at = @At(value = "INVOKE", target = "Lrwg2/world/ChunkManagerRealistic;getRiverJunctionStrength(II)F"),
        require = 0)
    private float chunker$junction(ChunkManagerRealistic manager, int x, int z) {
        var field = chunker$strengths(manager, x, z);
        return field == null ? manager.getRiverJunctionStrength(x, z) : field.junction(x, z);
    }
}
