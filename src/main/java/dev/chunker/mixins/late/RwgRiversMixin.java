package dev.chunker.mixins.late;

import java.util.concurrent.Executor;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import dev.chunker.integration.rwg.RwgRivers;
import rwg2.support.Mods;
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
        if (!Mods.ET_FUTURUM_CAVE_VINES || !getClass().equals(ChunkManagerRealistic.class)) return;
        if (chunker$rivers == null) chunker$rivers = new RwgRivers();
        chunker$rivers.prepare(chunkX, chunkZ, perlin, cell, executor);
    }

    @Override
    public boolean chunker$dry(int x, int z) {
        return chunker$rivers != null && chunker$rivers.dry(x, z, cell);
    }
}
