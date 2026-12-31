package dev.chunker.integration.rwg;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import dev.chunker.terrain.PopulationPreparation;
import dev.chunker.terrain.TerrainFrame;
import rwg2.util.CellNoise;
import rwg2.util.NoiseGenerator;
import rwg2.util.NoiseGeneratorWrapper;

public class RwgRivers {

    public interface Source extends PopulationPreparation {

        boolean chunker$dry(int x, int z);

        default Field chunker$riverField(int x, int z) {
            return null;
        }
    }

    // Published only after every column is complete. The arrays never return to a worker.
    public static class Field {

        private final int chunkX, chunkZ;
        private final float[] tunnels = new float[TerrainFrame.COLUMNS];
        private final float[] junctions = new float[TerrainFrame.COLUMNS];
        private boolean peak;

        private Field(int chunkX, int chunkZ, long seed, float[] offsets, RwgCells cells) {
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int index = z * 16 + x;
                    float warpedX = chunkX * 16 + x + offsets[z];
                    float warpedZ = chunkZ * 16 + z + offsets[16 + x];
                    cells.river(seed, warpedX / 1250D, warpedZ / 1250D, tunnels, junctions, index);
                    if (((x | z) & 1) == 0 && junctions[index] >= 0.35f) peak = true;
                }
            }
        }

        public boolean contains(int x, int z) {
            return chunkX == (x >> 4) && chunkZ == (z >> 4);
        }

        public float tunnel(int x, int z) {
            return tunnels[(z & 15) * 16 + (x & 15)];
        }

        public float junction(int x, int z) {
            return junctions[(z & 15) * 16 + (x & 15)];
        }

        public boolean mayHavePeak() {
            return peak;
        }
    }

    private long seed;
    private boolean simplex;
    private final RwgCells cells = new RwgCells();
    private final float[] offsets = new float[32];
    private CompletableFuture<Field> pending;

    private void warp(int x, int z, NoiseGenerator noise) {
        for (int i = 0; i < 16; i++) {
            offsets[i] = noise.noise1((z * 16 + i) / 240f) * 220f;
            offsets[16 + i] = noise.noise1((x * 16 + i) / 240f) * 220f;
        }
    }

    public Field detached(int x, int z, NoiseGenerator noise, long worldSeed) {
        warp(x, z, noise);
        return new Field(x, z, worldSeed, offsets, cells);
    }

    public void prepare(int x, int z, NoiseGenerator noise, CellNoise cell, Executor executor) {
        if (pending != null && !pending.isDone()) return;
        pending = null;
        if (cell.getClass() != CellNoise.class || cell.getDistanceMethod() != 0 || !RwgNoise.supports(noise)) return;
        seed = cell.getSeed();
        simplex = NoiseGeneratorWrapper.useOpenSimplex;
        // A loaded chunk may not have passed through terrain generation. Sample the live warp on the owner.
        warp(x, z, noise);
        try {
            pending = CompletableFuture.supplyAsync(() -> new Field(x, z, seed, offsets, cells), executor);
        } catch (RejectedExecutionException ignored) {
            // Saturation retains the original checks.
        }
    }

    public Field ready(int x, int z, CellNoise cell) {
        if (pending == null || !pending.isDone()
            || pending.isCompletedExceptionally()
            || cell.getClass() != CellNoise.class
            || cell.getSeed() != seed
            || cell.getDistanceMethod() != 0
            || simplex != NoiseGeneratorWrapper.useOpenSimplex) return null;
        var result = pending.getNow(null);
        return result != null && result.contains(x, z) ? result : null;
    }

    public boolean dry(int x, int z, CellNoise cell) {
        var field = ready(x, z, cell);
        return field != null && field.tunnel(x, z) == 0f && field.junction(x, z) == 0f;
    }
}
