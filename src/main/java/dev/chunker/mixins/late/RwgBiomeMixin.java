package dev.chunker.mixins.late;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;

import net.minecraft.world.chunk.IChunkProvider;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;

import dev.chunker.area.ChunkPos;
import dev.chunker.integration.rwg.RwgCells;
import dev.chunker.integration.rwg.RwgLandforms;
import dev.chunker.integration.rwg.RwgNoise;
import dev.chunker.integration.rwg.RwgSurface;
import dev.chunker.integration.rwg.RwgTerrain;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.TerrainPreparation;
import gnu.trove.map.hash.TLongObjectHashMap;
import rwg2.biomes.realistic.RealisticBiomeBase;
import rwg2.util.CellNoise;
import rwg2.util.ContinentalNoise;
import rwg2.util.NoiseGenerator;
import rwg2.util.NoiseSelector;
import rwg2.world.ChunkGeneratorRealistic;
import rwg2.world.ChunkManagerRealistic;

@Mixin(value = ChunkManagerRealistic.class, remap = false)
public abstract class RwgBiomeMixin
    implements RwgNoise.Source, RwgTerrain.Source, RwgLandforms.Source, TerrainPreparation.Windowed {

    @Shadow
    private NoiseGenerator perlin;
    @Shadow
    private CellNoise cell;
    @Shadow
    private CellNoise biomecell;
    @Shadow
    private NoiseGenerator climateWarp;
    @Shadow
    private ContinentalNoise continents;
    @Unique
    private RwgNoise chunker$noise;
    @Unique
    private RwgTerrain chunker$terrain;

    @Unique
    private static final String chunker$lookup = "getBiomeDataAt(II)Lrwg2/biomes/realistic/RealisticBiomeBase;";
    @Unique
    private long[] chunker$keys;
    @Unique
    private RealisticBiomeBase[] chunker$grid;
    @Unique
    private RwgCells chunker$cells;

    // Detached preview samplers must not initialize world save data or modify the live world's noise selector.
    @Redirect(
        method = "<init>(JZFF)V",
        at = @At(
            value = "INVOKE",
            target = "Lrwg2/util/NoiseSelector;createNoiseGenerator(J)Lrwg2/util/NoiseGenerator;"),
        require = 0)
    private NoiseGenerator chunker$selectNoise(long seed) {
        return (Object) this instanceof RwgSurface.Detached ? RwgNoise.detachedNoise(seed)
            : NoiseSelector.createNoiseGenerator(seed);
    }

    @Shadow
    private float getRawRiverStrength(float x, float z) {
        throw new AssertionError();
    }

    @Inject(method = "<init>(JZFF)V", at = @At("RETURN"), require = 0)
    private void chunker$settings(long seed, boolean continental, float climateWidth, float biomeWidth,
        CallbackInfo callback) {
        if (getClass().equals(ChunkManagerRealistic.class) && RwgNoise.supports(perlin)) {
            chunker$terrain = new RwgTerrain(seed, continental, climateWidth, biomeWidth, RwgNoise.simplex(perlin));
        }
    }

    @Override
    public RwgTerrain chunker$terrain() {
        if (chunker$terrain == null || !chunker$terrain.matches(cell.getSeed(), continents != null, perlin, cell)
            || !RwgNoise.supports(climateWarp)
            || RwgNoise.simplex(climateWarp) != RwgNoise.simplex(perlin)
            || biomecell.getClass() != CellNoise.class
            || biomecell.getSeed() != cell.getSeed()
            || biomecell.getDistanceMethod() != 0
            || biomecell.isUseDistance()) return null;
        return chunker$terrain;
    }

    @Override
    public RwgLandforms.Buffer chunker$landforms() {
        return continents instanceof RwgLandforms.Source source ? source.chunker$landforms() : null;
    }

    @Override
    public boolean prepareWindow(IChunkProvider provider, List<ChunkPos> required, Executor executor) {
        if (provider == null || provider.getClass() != ChunkGeneratorRealistic.class) return false;
        var terrain = chunker$terrain();
        return terrain != null && terrain.schedule(required, executor);
    }

    @Override
    public void releaseWindow() {
        if (chunker$terrain != null) chunker$terrain.clear();
    }

    @Override
    public int terrainWindow() {
        return chunker$terrain() == null ? 1 : 2;
    }

    @Override
    public void prepareTerrain(int chunkX, int chunkZ, Executor executor) {
        if (!getClass().equals(ChunkManagerRealistic.class)) return;
        var terrain = chunker$terrain();
        // Population provides enough lead time for a complete pass. A last-minute request only needs the
        // smaller river prefetch if the full pass has not finished.
        if (terrain == null || !terrain.prepare(chunkX, chunkZ, executor, ChunkAccess.generating())) {
            if (chunker$noise == null) chunker$noise = new RwgNoise();
            chunker$noise.prepare(chunkX, chunkZ, perlin, cell, executor);
            if (continents instanceof TerrainPreparation source) source.prepareTerrain(chunkX, chunkZ, executor);
        }
    }

    @Override
    public boolean chunker$simplex() {
        return RwgNoise.simplex(perlin);
    }

    @Override
    public RwgNoise chunker$noise() {
        return chunker$noise;
    }

    @Redirect(
        method = "getRiverStrength(IIFF)F",
        at = @At(value = "INVOKE", target = "Lrwg2/world/ChunkManagerRealistic;getRawRiverStrength(FF)F"),
        require = 0)
    private float chunker$river(ChunkManagerRealistic manager, float u, float v, int x, int z, float px, float pz) {
        if (chunker$noise != null && ChunkAccess.generating()) {
            float value = chunker$noise.river(x, z, u, v, cell);
            if (!Float.isNaN(value)) return value;
        }
        return getRawRiverStrength(u, v);
    }

    @Inject(method = "calculateRiver(IIFF[F)F", at = @At("HEAD"), require = 0)
    private void chunker$bed(int x, int z, float strength, float height, float[] sample,
        CallbackInfoReturnable<Float> callback) {
        // Pre-populate the river bed sample; RWG's method still applies volcano adjustments and the final blend.
        if (chunker$noise != null && strength < 0f
            && height > 59f
            && Float.isNaN(sample[2])
            && ChunkAccess.generating()) chunker$noise.riverBed(x, z, perlin, cell, sample);
    }

    @Unique
    private boolean chunker$canCache() {
        return (Object) this instanceof RwgSurface.Detached || ChunkAccess.generating();
    }

    // Enable the 8-block biome cache only after observing RWG clear its map, so a missing hook safely leaves caching
    // disabled.
    @Inject(
        method = chunker$lookup,
        at = @At(value = "INVOKE", target = "Lgnu/trove/map/hash/TLongObjectHashMap;clear()V"),
        require = 0)
    private void chunker$clear(int x, int z, CallbackInfoReturnable<RealisticBiomeBase> callback) {
        if (chunker$grid != null) Arrays.fill(chunker$grid, null);
        else if (chunker$canCache()) {
            chunker$keys = new long[1024];
            chunker$grid = new RealisticBiomeBase[1024];
        }
    }

    @Unique
    private static int chunker$slot(int x, int z) {
        return ((x >> 3) & 31) | (((z >> 3) & 31) << 5);
    }

    // Redirect map.get instead of injecting at HEAD to avoid allocating a cancellable callback on every block lookup.
    @Redirect(
        method = chunker$lookup,
        at = @At(value = "INVOKE", target = "Lgnu/trove/map/hash/TLongObjectHashMap;get(J)Ljava/lang/Object;"),
        require = 0)
    private Object chunker$reuse(TLongObjectHashMap<RealisticBiomeBase> map, long key, int x, int z) {
        if (((x | z) & 7) == 0 && chunker$grid != null && chunker$canCache()) {
            int slot = chunker$slot(x, z);
            var biome = chunker$grid[slot];
            if (biome != null && chunker$keys[slot] == ChunkPos.key(x, z)) return biome;
        }
        return map.get(key);
    }

    // Cache results at TAIL so only entries RWG has already stored in both its biome and climate maps are cached.
    @ModifyReturnValue(method = chunker$lookup, at = @At("TAIL"), require = 0)
    private RealisticBiomeBase chunker$remember(RealisticBiomeBase biome, int x, int z) {
        if (((x | z) & 7) == 0 && chunker$grid != null && chunker$canCache()) {
            int slot = chunker$slot(x, z);
            chunker$keys[slot] = ChunkPos.key(x, z);
            chunker$grid[slot] = biome;
        }
        return biome;
    }

    @Unique
    private RwgCells chunker$cells() {
        if (chunker$cells == null) chunker$cells = new RwgCells();
        return chunker$cells;
    }

    @Redirect(
        method = { "getClimateAt(II)I", "getClimateValue(II)F", "getBandedHumidityX([D)D", "sampleBiomeSelector(II)F" },
        at = @At(value = "INVOKE", target = "Lrwg2/util/CellNoise;noise(DDD)F", ordinal = 0),
        require = 0)
    private float chunker$cellValue(CellNoise noise, double x, double z, double frequency) {
        if (!chunker$canCache()) return noise.noise(x, z, frequency);
        return chunker$cells().noise(noise, x, z, frequency);
    }

    @Redirect(
        method = "getLandBiomeAt(III)Lrwg2/biomes/realistic/RealisticBiomeBase;",
        at = @At(value = "INVOKE", target = "Lrwg2/util/CellNoise;sampleTwo2D(DDD[D)V"),
        require = 0)
    private void chunker$border(CellNoise noise, double x, double z, double frequency, double[] output) {
        if (chunker$canCache()) chunker$cells().sampleTwo(noise, x, z, frequency, output);
        else noise.sampleTwo2D(x, z, frequency, output);
    }
}
