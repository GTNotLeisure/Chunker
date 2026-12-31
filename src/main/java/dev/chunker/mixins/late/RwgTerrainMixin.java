package dev.chunker.mixins.late;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.integration.rwg.RwgColumns;
import dev.chunker.integration.rwg.RwgLandforms;
import dev.chunker.integration.rwg.RwgMountains;
import dev.chunker.integration.rwg.RwgNoise;
import dev.chunker.integration.rwg.RwgSurface;
import dev.chunker.integration.rwg.RwgTerrain;
import dev.chunker.integration.rwg.RwgTerrain.Columns;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.MapCandidates;
import dev.chunker.terrain.TerrainFrame;
import rwg2.biomes.realistic.RealisticBiomeBase;
import rwg2.util.CanyonColor;
import rwg2.util.CellNoise;
import rwg2.util.NoiseGenerator;
import rwg2.util.NoiseSelector;
import rwg2.world.ChunkGeneratorRealistic;
import rwg2.world.ChunkManagerRealistic;

@Mixin(value = ChunkGeneratorRealistic.class, remap = false)
public abstract class RwgTerrainMixin implements RwgTerrain.Output, MapCandidates.Source {

    @Shadow
    @Final
    private Block[] chunkBlocks;
    @Shadow
    @Final
    private byte[] chunkMetadata;
    @Shadow
    @Final
    private BiomeGenBase[] baseBiomesList;
    @Shadow
    @Final
    private Random rand;
    @Shadow
    @Final
    private int[] biomeData;
    @Shadow
    @Final
    private long worldSeed;
    @Shadow
    @Final
    private World worldObj;
    @Shadow
    @Final
    private ChunkManagerRealistic cmr;
    @Shadow
    @Final
    private boolean continental;
    @Shadow
    @Final
    private NoiseGenerator perlin;
    @Shadow
    @Final
    private CellNoise cell;
    @Shadow
    @Final
    private RealisticBiomeBase[] biomesForGeneration;
    @Shadow
    @Final
    private float[] testHeight;
    @Shadow
    @Final
    private float[] riverBedHeight;
    @Shadow
    @Final
    private float[] mountainChainWeight;
    @Shadow
    @Final
    private float[] mountainChainRiverHost;
    @Shadow
    @Final
    private float[] riverStrength;
    @Shadow
    @Final
    private float[] riverSample;
    @Shadow
    @Final
    private float[] continentValues;
    @Shadow
    @Final
    private byte[] volcanoSurfaceDepth;
    @Shadow
    @Final
    private float[] mapGenBiomes;

    @Unique
    private RwgMountains chunker$mountains;
    @Unique
    private Columns chunker$columns;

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

    @Override
    public MapCandidates chunker$candidates(int x, int z) {
        if (!getClass().equals(ChunkGeneratorRealistic.class) || !ChunkAccess.generatingIn(worldObj)
            || !(cmr instanceof RwgTerrain.Source source)) return null;
        var terrain = source.chunker$terrain();
        return terrain == null ? null : terrain.candidates(worldObj, x, z);
    }

    @Override
    public Columns chunker$columns() {
        if (chunker$columns == null) {
            chunker$columns = new Columns(
                biomesForGeneration,
                testHeight,
                riverBedHeight,
                mountainChainWeight,
                mountainChainRiverHost,
                riverStrength,
                continentValues,
                volcanoSurfaceDepth,
                mapGenBiomes,
                biomeData,
                riverSample);
        }
        return chunker$columns;
    }

    // Only consume the dense pass for this live generator's own buffers. External callers and preview samplers
    // can request other strides or supply partially populated arrays.
    @Inject(
        method = "getNewNoise(Lrwg2/world/ChunkManagerRealistic;II[Lrwg2/biomes/realistic/RealisticBiomeBase;)[F",
        at = @At("HEAD"),
        cancellable = true,
        require = 0)
    private void chunker$usePrepared(ChunkManagerRealistic manager, int x, int z, RealisticBiomeBase[] biomes,
        CallbackInfoReturnable<float[]> callback) {
        if (manager != cmr || biomes != biomesForGeneration
            || !ChunkAccess.generatingIn(worldObj)
            || !getClass().equals(ChunkGeneratorRealistic.class)
            || !(manager instanceof RwgTerrain.Source source)) return;
        var terrain = source.chunker$terrain();
        if (terrain == null || !terrain.matches(worldSeed, continental, perlin, cell)) return;
        var buffer = manager instanceof RwgLandforms.Source forms ? forms.chunker$landforms() : null;
        if (terrain.apply(x, z, chunker$columns(), buffer)) callback.setReturnValue(testHeight);
    }

    // Both RWG and our dense pass assign all 65,536 cells before the first consumer.
    // Keep metadata and biome resets, which have different partial-write semantics.
    @WrapWithCondition(
        method = "func_73154_d",
        at = @At(
            value = "INVOKE",
            target = "Ljava/util/Arrays;fill([Ljava/lang/Object;Ljava/lang/Object;)V",
            ordinal = 0),
        require = 0)
    private boolean chunker$clearBlocks(Object[] target, Object value) {
        return target != chunkBlocks || value != null
            || !getClass().equals(ChunkGeneratorRealistic.class)
            || !ChunkAccess.generatingIn(worldObj);
    }

    // Commit only into the original array owned by this generator. RWG continues from river carving
    // with its own array identities, Forge events, structure generators and random streams intact.
    @Inject(method = "generateTerrain", at = @At("HEAD"), cancellable = true, require = 0)
    private void chunker$commitTerrain(ChunkManagerRealistic manager, int x, int z, Block[] blocks, byte[] metadata,
        RealisticBiomeBase[] biomes, CallbackInfo callback) {
        if (manager != cmr || blocks != chunkBlocks
            || biomes != biomesForGeneration
            || !ChunkAccess.generatingIn(worldObj)
            || !getClass().equals(ChunkGeneratorRealistic.class)
            || !(manager instanceof RwgTerrain.Source source)) return;
        var terrain = source.chunker$terrain();
        if (terrain == null || !terrain.matches(worldSeed, continental, perlin, cell)) return;
        var buffer = manager instanceof RwgLandforms.Source forms ? forms.chunker$landforms() : null;
        if (!terrain.apply(x << 4, z << 4, chunker$columns(), buffer, blocks)) return;
        var batch = ChunkAccess.populationBatch(worldObj);
        if (batch != null && metadata == chunkMetadata) batch.stageTerrain(x, z, blocks, metadata, terrain.sections());
        callback.cancel();
    }

    // RWG 2.0.9 initializes its outer loop only after ReplaceBiomeBlocks and the DENY return.
    // Native event subscribers see the original unpainted arrays and may still veto this pass.
    @Inject(
        method = "replaceBlocksForBiome",
        at = @At(value = "CONSTANT", args = "intValue=0", ordinal = 0),
        cancellable = true,
        require = 0)
    private void chunker$commitSurface(int x, int z, Block[] blocks, byte[] metadata, RealisticBiomeBase[] biomes,
        BiomeGenBase[] base, float[] heights, CallbackInfo callback) {
        if (blocks != chunkBlocks || metadata != chunkMetadata
            || biomes != biomesForGeneration
            || base != baseBiomesList
            || heights != testHeight
            || !ChunkAccess.generatingIn(worldObj)
            || !getClass().equals(ChunkGeneratorRealistic.class)
            || !(cmr instanceof RwgTerrain.Source source)) return;
        var terrain = source.chunker$terrain();
        if (terrain != null && terrain.matches(worldSeed, continental, perlin, cell)
            && terrain.paint(x, z, blocks, metadata, base, rand, chunker$columns())) callback.cancel();
    }

    // An incomplete worker never delays the owner. Fall back to filling the live block array here.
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
