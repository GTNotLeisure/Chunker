package dev.chunker.integration.rwg;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import dev.chunker.terrain.TerrainFrame;
import rwg2.config.ContinentalConfig;
import rwg2.config.MigrationConfig;
import rwg2.util.ContinentalNoise;
import rwg2.util.NoiseGeneratorWrapper;

public class RwgLandforms extends ContinentalNoise {

    public interface Source {

        Buffer chunker$landforms();
    }

    // Dense sampling already computes these landforms alongside the heights.
    public static class Buffer {

        private final long seed;
        private final Geometry geometry;
        private Object[] columns;
        private int mode;
        private float volcanoChance;
        private boolean collecting;

        public Buffer(long seed, Geometry geometry) {
            this.seed = seed;
            this.geometry = geometry;
        }

        public boolean collecting() {
            return collecting;
        }

        private static int mode() {
            return (NoiseGeneratorWrapper.useOpenSimplex ? 1 : 0)
                | (ContinentalConfig.averageLandmarksPerTypeAndContinent > 0 ? 2 : 0)
                | (ContinentalConfig.perContinentTaintedLand && ContinentalConfig.averageTaintedLandPerContinent > 0 ? 4
                    : 0);
        }

        public Object column(ThreadLocal<?> local, int x, int z, RwgLandforms fallback) {
            int current = mode();
            if (columns == null || current != mode || volcanoChance != ContinentalConfig.largeIslandVolcanoChance) {
                columns = new Object[TerrainFrame.COLUMNS];
                mode = current;
                volcanoChance = ContinentalConfig.largeIslandVolcanoChance;
            }
            if (fallback != null) columns = fallback.take(x, z, columns);
            return RwgLandforms.column(columns, local, x, z);
        }

        public void collect() {
            collecting = true;
        }

        // Only the owner may exchange arrays, after completion and before submitting the next pass.
        public void transferTo(Buffer target) {
            if (!collecting || target == null
                || target.collecting
                || columns == null
                || seed != target.seed
                || !geometry.equals(target.geometry)
                || mode != mode()
                || volcanoChance != ContinentalConfig.largeIslandVolcanoChance) return;
            var previous = target.columns;
            target.columns = columns;
            columns = target.mode == mode && target.volcanoChance == volcanoChance ? previous : null;
            target.mode = mode;
            target.volcanoChance = volcanoChance;
        }
    }

    public record Geometry(float minWidth, float maxWidth, float oceanWidth, float oceanGap, float oceanFraction,
        float minIsland, float maxIsland, float islands, float volcanoes, float landmarks, boolean tainted,
        float patches) {

        public static Geometry current() {
            return new Geometry(
                ContinentalConfig.minimumContinentWidth,
                ContinentalConfig.maximumContinentWidth,
                ContinentalConfig.averageOceanWidth,
                ContinentalConfig.minimumOceanWidth,
                ContinentalConfig.maximumOceanFraction,
                ContinentalConfig.minimumIslandWidth,
                ContinentalConfig.maximumIslandWidth,
                ContinentalConfig.islandPlacementChance,
                ContinentalConfig.largeIslandVolcanoChance,
                ContinentalConfig.averageLandmarksPerTypeAndContinent,
                ContinentalConfig.perContinentTaintedLand,
                ContinentalConfig.averageTaintedLandPerContinent);
        }
    }

    private final Geometry geometry;
    private Object[] columns = new Object[TerrainFrame.COLUMNS];
    private CompletableFuture<Void> pending;
    private int originX, originZ;
    private boolean failed;

    public RwgLandforms(long seed, Geometry geometry) {
        super(seed);
        this.geometry = geometry;
    }

    // Only one background task may use this sampler's mutable maps and column buffer at a time.
    public void prepare(int chunkX, int chunkZ, Executor executor) {
        if (failed || pending != null && !pending.isDone()) return;
        if (pending != null && !usable()) return;
        int x = (chunkX << 4) + MigrationConfig.landmassOffsetX;
        int z = (chunkZ << 4) + MigrationConfig.landmassOffsetZ;
        if (pending != null && originX == x && originZ == z) return;
        pending = null;
        if (!geometry.equals(Geometry.current())) return;
        originX = x;
        originZ = z;
        try {
            pending = CompletableFuture.runAsync(() -> sample(x, z), executor);
        } catch (RejectedExecutionException ignored) {
            // Prefetch is optional when the worker queue is full.
        }
    }

    private void sample(int x, int z) {
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) getValue(x + dx, z + dz);
        }
    }

    public Object column(ThreadLocal<?> local, int x, int z) {
        return column(columns, local, x, z);
    }

    public static Object column(Object[] buffer, ThreadLocal<?> local, int x, int z) {
        int index = (z & 15) * 16 + (x & 15);
        if (buffer[index] == null) {
            local.remove();
            buffer[index] = local.get();
            local.remove();
        }
        return buffer[index];
    }

    // Never reuse a sampler that failed or became stale, because RWG marks columns valid before finishing their
    // landmarks.
    private boolean usable() {
        if (pending.isCompletedExceptionally() || !geometry.equals(Geometry.current())) {
            pending = null;
            columns = null;
            failed = true;
            return false;
        }
        return true;
    }

    // Only the owner may swap the two column buffers.
    public Object[] take(int x, int z, Object[] previous) {
        if (pending == null) return previous;
        int offset = (x - originX) | (z - originZ);
        // Wait for dense per-block sampling rather than swapping on a coarse neighboring biome-grid lookup.
        if ((offset & ~15) != 0 || (offset & 7) == 0 || !pending.isDone() || !usable()) return previous;
        pending = null;
        Object[] ready = columns;
        columns = previous;
        return ready;
    }
}
