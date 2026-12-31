package dev.chunker.mixins.late;

import java.util.concurrent.Executor;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import dev.chunker.integration.rwg.RwgRivers;
import dev.chunker.integration.rwg.RwgTerrain;
import rwg2.util.CellNoise;
import rwg2.util.NoiseGenerator;
import rwg2.world.ChunkManagerRealistic;

@Mixin(value = ChunkManagerRealistic.class, remap = false)
public abstract class RwgRiversMixin implements RwgRivers.Source {

    @Shadow
    private CellNoise cell;
    @Shadow
    private NoiseGenerator perlin;
    @Unique
    private RwgRivers chunker$rivers;

    @Override
    public void preparePopulation(int chunkX, int chunkZ, Executor executor) {
        if (!getClass().equals(ChunkManagerRealistic.class) || chunker$riverField(chunkX << 4, chunkZ << 4) != null)
            return;
        if (chunker$rivers == null) chunker$rivers = new RwgRivers();
        chunker$rivers.prepare(chunkX, chunkZ, perlin, cell, executor);
    }

    @Override
    public boolean chunker$dry(int x, int z) {
        var field = chunker$riverField(x, z);
        return field != null && field.tunnel(x, z) == 0f && field.junction(x, z) == 0f;
    }

    @Override
    public RwgRivers.Field chunker$riverField(int x, int z) {
        if (!getClass().equals(ChunkManagerRealistic.class)) return null;
        if ((Object) this instanceof RwgTerrain.Source source) {
            var terrain = source.chunker$terrain();
            var field = terrain == null ? null : terrain.rivers(x, z);
            if (field != null) return field;
        }
        return chunker$rivers == null ? null : chunker$rivers.ready(x, z, cell);
    }
}
