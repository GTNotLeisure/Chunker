package dev.chunker.mixins.late;

import net.minecraft.block.Block;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.integration.rwg.RwgColumns;
import dev.chunker.integration.rwg.RwgMountains;
import dev.chunker.integration.rwg.RwgNoise;
import dev.chunker.integration.rwg.RwgSurface;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.TerrainFrame;
import rwg2.biomes.realistic.RealisticBiomeBase;
import rwg2.util.CanyonColor;
import rwg2.util.NoiseGenerator;
import rwg2.util.NoiseSelector;
import rwg2.world.ChunkGeneratorRealistic;
import rwg2.world.ChunkManagerRealistic;

@Mixin(value = ChunkGeneratorRealistic.class, remap = false)
public abstract class RwgTerrainMixin {

    @Shadow
    @Final
    private int[] biomeData;
    @Shadow
    @Final
    private long worldSeed;

    @Unique
    private RwgMountains chunker$mountains;

    @Unique
    private static final String chunker$sample = "getNewNoise(Lrwg2/world/ChunkManagerRealistic;II[Lrwg2/biomes/realistic/RealisticBiomeBase;I)[F";

    @Unique
    private static final String chunker$init = "<init>(Lnet/minecraft/world/World;Lrwg2/world/ChunkManagerRealistic;JZZ)V";

    // Detached preview samplers must not initialize world save data or modify the live world's noise selector.
    @Redirect(
        method = chunker$init,
        at = @At(
            value = "INVOKE",
            target = "Lrwg2/util/NoiseSelector;createNoiseGenerator(J)Lrwg2/util/NoiseGenerator;"),
        require = 0)
    private NoiseGenerator chunker$selectNoise(long seed) {
        return (Object) this instanceof RwgSurface.Detached ? RwgNoise.detachedNoise(seed)
            : NoiseSelector.createNoiseGenerator(seed);
    }

    @Redirect(
        method = chunker$init,
        at = @At(value = "INVOKE", target = "Lrwg2/util/CanyonColor;init(J)V"),
        require = 0)
    private void chunker$initializeCanyon(long seed) {
        if (!((Object) this instanceof RwgSurface.Detached)) CanyonColor.init(seed);
    }

    @Shadow
    private float nearbyMountainChainInfluence(int x, int z) {
        throw new AssertionError();
    }

    @Redirect(
        method = chunker$sample,
        at = @At(value = "INVOKE", target = "Lrwg2/util/NoiseGenerator;noise2(FF)F", ordinal = 0),
        require = 0)
    private float chunker$variation(NoiseGenerator noise, float u, float v, ChunkManagerRealistic manager, int x, int z,
        RealisticBiomeBase[] biomes, int stride) {
        if (manager instanceof RwgNoise.Source source && source.chunker$noise() != null && ChunkAccess.generating()) {
            float value = source.chunker$noise()
                .biome(noise, worldSeed, u, v);
            if (!Float.isNaN(value)) return value;
        }
        return noise.noise2(u, v);
    }

    @Redirect(
        method = chunker$sample,
        at = @At(value = "INVOKE", target = "Lrwg2/world/ChunkGeneratorRealistic;nearbyMountainChainInfluence(II)F"),
        require = 0)
    private float chunker$influence(ChunkGeneratorRealistic generator, int x, int z) {
        if (biomeData.length != RwgMountains.SAMPLES
            || !((Object) this instanceof RwgSurface.Detached) && !ChunkAccess.generating())
            return nearbyMountainChainInfluence(x, z);
        // Every supported stride visits (0, 0) first right after the biome grid is populated, so prepare the mountain
        // lookup there.
        if (x == 0 && z == 0) {
            if (chunker$mountains == null) chunker$mountains = new RwgMountains();
            chunker$mountains.prepare(biomeData);
        }
        return chunker$mountains == null ? nearbyMountainChainInfluence(x, z) : chunker$mountains.influence(x, z);
    }

    // Let RWG run its full noise pass and side effects, and only replace the final stone/water column fill.
    @Inject(
        method = "generateTerrain",
        at = @At(
            value = "INVOKE_ASSIGN",
            target = "Lrwg2/world/ChunkGeneratorRealistic;getNewNoise(Lrwg2/world/ChunkManagerRealistic;II[Lrwg2/biomes/realistic/RealisticBiomeBase;)[F"),
        cancellable = true,
        require = 0)
    private void chunker$fillColumns(ChunkManagerRealistic manager, int x, int z, Block[] blocks, byte[] metadata,
        RealisticBiomeBase[] biomes, CallbackInfo callback, @Local float[] heights) {
        if (!ChunkAccess.generating()) return;
        for (int i = 0; i < TerrainFrame.COLUMNS; i++) RwgColumns.fill(blocks, i, heights[i]);
        callback.cancel();
    }
}
