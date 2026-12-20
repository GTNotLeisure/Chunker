package dev.chunker.integration.rwg;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

import dev.chunker.terrain.TerrainFrame;
import dev.chunker.terrain.TerrainPreparation;
import rwg2.util.CellNoise;
import rwg2.util.NoiseGenerator;
import rwg2.util.NoiseGeneratorWrapper;
import rwg2.util.OpenSimplexNoise;
import rwg2.util.PerlinNoise;

public class RwgNoise {

    private static final ThreadLocal<Boolean> CONSTRUCTION_MODE = new ThreadLocal<>();

    public interface Source extends TerrainPreparation {

        boolean chunker$simplex();

        RwgNoise chunker$noise();
    }

    private static class Samples {

        private final float[] offsets = new float[32];
        private final float[] rivers = new float[TerrainFrame.COLUMNS];
        private final float[] biomes = new float[TerrainFrame.COLUMNS];
        private final float[] carving = new float[TerrainFrame.COLUMNS];
        private final float[] beds = new float[TerrainFrame.COLUMNS];
    }

    private long seed;
    private int baseX, baseZ;
    private NoiseGenerator sampler;
    private final RwgCells cells = new RwgCells();
    private final Samples samples = new Samples();
    private CompletableFuture<Samples> pending;

    public static boolean mode() {
        var mode = CONSTRUCTION_MODE.get();
        return mode != null ? mode : NoiseGeneratorWrapper.useOpenSimplex;
    }

    // RWG invokes its noise factory from superclass constructors before subclass fields are initialized.
    public static <T> T withMode(boolean simplex, Supplier<T> factory) {
        var previous = CONSTRUCTION_MODE.get();
        CONSTRUCTION_MODE.set(simplex);
        try {
            return factory.get();
        } finally {
            if (previous == null) CONSTRUCTION_MODE.remove();
            else CONSTRUCTION_MODE.set(previous);
        }
    }

    public static NoiseGenerator detachedNoise(long seed) {
        return fixed(seed, mode());
    }

    private static NoiseGenerator fixed(long seed, boolean simplex) {
        return simplex ? new OpenSimplexNoise(seed) : new PerlinNoise(seed);
    }

    private static boolean supports(NoiseGenerator noise) {
        return noise.getClass() == PerlinNoise.class || noise.getClass() == OpenSimplexNoise.class
            || noise.getClass() == NoiseGeneratorWrapper.class;
    }

    public static boolean simplex(NoiseGenerator noise) {
        return noise.getClass() == OpenSimplexNoise.class
            || noise.getClass() == NoiseGeneratorWrapper.class && NoiseGeneratorWrapper.useOpenSimplex;
    }

    public void prepare(int chunkX, int chunkZ, NoiseGenerator noise, CellNoise cell, Executor executor) {
        if (pending != null && !pending.isDone()) return;
        if (!supports(noise) || cell.getClass() != CellNoise.class || cell.getDistanceMethod() != 0) {
            pending = null;
            return;
        }
        boolean useSimplex = simplex(noise);
        if (baseX == chunkX << 4 && baseZ == chunkZ << 4
            && seed == cell.getSeed()
            && useSimplex == (sampler instanceof OpenSimplexNoise)
            && ready() != null) return;
        pending = null;
        if (sampler == null || seed != cell.getSeed() || useSimplex != (sampler instanceof OpenSimplexNoise)) {
            seed = cell.getSeed();
            // Use a private noise generator with a fixed mode instead of NoiseSelector, which mutates shared state.
            sampler = fixed(seed, useSimplex);
        }
        baseX = chunkX << 4;
        baseZ = chunkZ << 4;
        try {
            // Only one task writes to the sample arrays, and the server reads them only after the task completes.
            pending = submit(baseX, baseZ, seed, sampler, cells, samples, executor);
        } catch (RejectedExecutionException ignored) {
            // Drop the prefetch if the executor is full so chunk encoding and delivery take priority.
        }
    }

    private static CompletableFuture<Samples> submit(int x, int z, long seed, NoiseGenerator noise, RwgCells cells,
        Samples samples, Executor executor) {
        return CompletableFuture.supplyAsync(() -> sample(x, z, seed, noise, cells, samples), executor);
    }

    private static Samples sample(int baseX, int baseZ, long seed, NoiseGenerator noise, RwgCells cells,
        Samples samples) {
        var offsets = samples.offsets;
        var rivers = samples.rivers;
        for (int i = 0; i < 16; i++) {
            offsets[i] = noise.noise1((baseZ + i) / 240f) * 220f;
            offsets[16 + i] = noise.noise1((baseX + i) / 240f) * 220f;
        }
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int index = (x << 4) | z;
                float u = baseX + x + offsets[z];
                float v = baseZ + z + offsets[16 + x];
                double gap = cells.borderGap(seed, u / 1250D, v / 1250D);
                rivers[index] = RwgCells.border(gap, 50D / 300D);
                int worldX = baseX + x, worldZ = baseZ + z;
                samples.biomes[index] = noise.noise2(worldX / 15f, worldZ / 15f);
                if (rivers[index] < 0f) {
                    samples.carving[index] = RwgCells.border(gap, 50D / 1300D);
                    samples.beds[index] = 59f + noise.noise2(worldX / 12f, worldZ / 12f) * 2f
                        + noise.noise2(worldX / 8f, worldZ / 8f) * 1.5f;
                }
            }
        }
        return samples;
    }

    private Samples ready() {
        return pending == null || !pending.isDone() || pending.isCompletedExceptionally() ? null : pending.getNow(null);
    }

    private Samples matching(int x, int z, float u, float v, CellNoise cell) {
        int dx = x - baseX, dz = z - baseZ;
        if (((dx | dz) & ~15) != 0 || cell.getClass() != CellNoise.class
            || seed != cell.getSeed()
            || cell.getDistanceMethod() != 0) return null;
        var samples = ready();
        // Verify that the precomputed warped coordinates match the caller's inputs before reusing cached samples.
        return samples != null && x + samples.offsets[dz] == u && z + samples.offsets[16 + dx] == v ? samples : null;
    }

    public float river(int x, int z, float u, float v, CellNoise cell) {
        var samples = matching(x, z, u, v, cell);
        return samples == null ? Float.NaN : samples.rivers[((x - baseX) << 4) | (z - baseZ)];
    }

    public void riverBed(int x, int z, NoiseGenerator noise, CellNoise cell, float[] sample) {
        if (!supports(noise) || simplex(noise) != (sampler instanceof OpenSimplexNoise)) return;
        var samples = matching(x, z, sample[0], sample[1], cell);
        int index = ((x - baseX) << 4) | (z - baseZ);
        if (samples != null && samples.rivers[index] < 0f) {
            sample[2] = samples.carving[index];
            sample[3] = samples.beds[index];
        }
    }

    public float biome(NoiseGenerator noise, long worldSeed, float u, float v) {
        if (worldSeed != seed || !supports(noise) || simplex(noise) != (sampler instanceof OpenSimplexNoise))
            return Float.NaN;
        int x = Math.round(u * 15f), z = Math.round(v * 15f);
        int dx = x - baseX, dz = z - baseZ;
        // Verify the exact floating-point ratio because near the world border multiple integer coordinates can round to
        // the same input.
        if (((dx | dz) & ~15) != 0 || x / 15f != u || z / 15f != v) return Float.NaN;
        var samples = ready();
        return samples == null ? Float.NaN : samples.biomes[(dx << 4) | dz];
    }
}
