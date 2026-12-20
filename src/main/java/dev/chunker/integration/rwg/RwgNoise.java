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

    private record Samples(float[] offsets, float[] rivers, float[] biomes, float[] carving, float[] beds) {}

    private long seed;
    private int baseX, baseZ;
    private NoiseGenerator sampler;
    private CompletableFuture<Samples> pending;

    public static boolean mode() {
        var mode = CONSTRUCTION_MODE.get();
        return mode != null ? mode : NoiseGeneratorWrapper.useOpenSimplex;
    }

    // RWG calls its noise factory inside superclass constructors, before subclass fields are assigned.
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
            // NoiseSelector changes shared settings. Use a private, fixed implementation instead.
            sampler = fixed(seed, useSimplex);
        }
        baseX = chunkX << 4;
        baseZ = chunkZ << 4;
        try {
            pending = submit(baseX, baseZ, seed, sampler, executor);
        } catch (RejectedExecutionException ignored) {
            // Encoding and delivery take precedence.
        }
    }

    private static CompletableFuture<Samples> submit(int x, int z, long seed, NoiseGenerator noise, Executor executor) {
        return CompletableFuture.supplyAsync(() -> sample(x, z, seed, noise), executor);
    }

    private static Samples sample(int baseX, int baseZ, long seed, NoiseGenerator noise) {
        var cell = new CellNoise(seed, (short) 0);
        var offsets = new float[32];
        var rivers = new float[TerrainFrame.COLUMNS];
        var biomes = new float[TerrainFrame.COLUMNS];
        var carving = new float[TerrainFrame.COLUMNS];
        var beds = new float[TerrainFrame.COLUMNS];
        for (int i = 0; i < 16; i++) {
            offsets[i] = noise.noise1((baseZ + i) / 240f) * 220f;
            offsets[16 + i] = noise.noise1((baseX + i) / 240f) * 220f;
        }
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int index = (x << 4) | z;
                float u = baseX + x + offsets[z];
                float v = baseZ + z + offsets[16 + x];
                rivers[index] = cell.border(u / 1250D, v / 1250D, 50D / 300D, 1f);
                int worldX = baseX + x, worldZ = baseZ + z;
                biomes[index] = noise.noise2(worldX / 15f, worldZ / 15f);
                if (rivers[index] < 0f) {
                    carving[index] = cell.border(u / 1250D, v / 1250D, 50D / 1300D, 1f);
                    beds[index] = 59f + noise.noise2(worldX / 12f, worldZ / 12f) * 2f
                        + noise.noise2(worldX / 8f, worldZ / 8f) * 1.5f;
                }
            }
        }
        return new Samples(offsets, rivers, biomes, carving, beds);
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
        // Match the actual warped coordinates before replacing the raw border calculation.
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
        // Near the world border several integer positions can map to the same noise input.
        if (((dx | dz) & ~15) != 0 || x / 15f != u || z / 15f != v) return Float.NaN;
        var samples = ready();
        return samples == null ? Float.NaN : samples.biomes[(dx << 4) | dz];
    }
}
