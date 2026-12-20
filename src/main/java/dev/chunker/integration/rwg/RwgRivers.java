package dev.chunker.integration.rwg;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import dev.chunker.terrain.PopulationPreparation;
import dev.chunker.terrain.TerrainFrame;
import rwg2.util.CellNoise;
import rwg2.util.NoiseGenerator;
import rwg2.util.NoiseGeneratorWrapper;
import rwg2.util.OpenSimplexNoise;
import rwg2.util.PerlinNoise;

public class RwgRivers {

    public interface Source extends PopulationPreparation {

        boolean chunker$dry(int x, int z);
    }

    private int chunkX, chunkZ;
    private long seed;
    private boolean simplex;
    private final RwgCells cells = new RwgCells();
    private final float[] offsets = new float[32];
    private final boolean[] columns = new boolean[TerrainFrame.COLUMNS];
    private CompletableFuture<boolean[]> dry;

    public void prepare(int x, int z, NoiseGenerator warp, CellNoise cell, Executor executor) {
        if (dry != null && !dry.isDone()) return;
        dry = null;
        if (cell.getClass() != CellNoise.class || cell.getDistanceMethod() != 0) return;
        if (warp.getClass() != PerlinNoise.class && warp.getClass() != OpenSimplexNoise.class
            && warp.getClass() != NoiseGeneratorWrapper.class) return;
        chunkX = x;
        chunkZ = z;
        seed = cell.getSeed();
        simplex = NoiseGeneratorWrapper.useOpenSimplex;
        // Precompute both independent warp axes on the owning thread so the worker never accesses the world or chunk
        // manager.
        for (int i = 0; i < 16; i++) {
            offsets[i] = warp.noise1((z * 16 + i) / 240f) * 220f;
            offsets[16 + i] = warp.noise1((x * 16 + i) / 240f) * 220f;
        }
        try {
            dry = CompletableFuture.supplyAsync(() -> sample(x * 16, z * 16), executor);
        } catch (RejectedExecutionException ignored) {
            // Drop the prefetch if the executor is full; the server will fall back to the original river check.
        }
    }

    private boolean[] sample(int baseX, int baseZ) {
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                float warpedX = baseX + x + offsets[z];
                float warpedZ = baseZ + z + offsets[16 + x];
                double u = warpedX / 1250D, v = warpedZ / 1250D;
                columns[z * 16 + x] = cells.dry(seed, u, v, 9D / 1250D, 60D / 1250D);
            }
        }
        return columns;
    }

    public boolean dry(int x, int z, CellNoise cell) {
        if (dry == null || !dry.isDone()
            || dry.isCompletedExceptionally()
            || chunkX != (x >> 4)
            || chunkZ != (z >> 4)
            || cell.getSeed() != seed
            || cell.getDistanceMethod() != 0
            || simplex != NoiseGeneratorWrapper.useOpenSimplex) return false;
        var columns = dry.getNow(null);
        return columns != null && columns[(z & 15) * 16 + (x & 15)];
    }
}
