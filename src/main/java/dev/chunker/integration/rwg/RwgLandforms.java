package dev.chunker.integration.rwg;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import dev.chunker.terrain.TerrainFrame;
import rwg2.config.ContinentalConfig;
import rwg2.config.MigrationConfig;
import rwg2.util.ContinentalNoise;

public class RwgLandforms extends ContinentalNoise {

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

    // One task owns this sampler's mutable island and landmark maps and its column buffer at a time.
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
            // Optional work may be dropped without delaying the server.
        }
    }

    private void sample(int x, int z) {
        // RWG's value query computes the entire native landform, including islands, caves and volcanoes.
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

    // RWG marks a column valid before finishing its landmarks. Never recycle a partially written sampler.
    private boolean usable() {
        if (pending.isCompletedExceptionally() || !geometry.equals(Geometry.current())) {
            pending = null;
            columns = null;
            failed = true;
            return false;
        }
        return true;
    }

    // Called by the owner only. A successful exchange transfers exclusive ownership of both buffers.
    public Object[] take(int x, int z, Object[] previous) {
        if (pending == null) return previous;
        int offset = (x - originX) | (z - originZ);
        // A neighboring biome grid can touch this chunk first. Wait for dense sampling before exchanging.
        if ((offset & ~15) != 0 || (offset & 7) == 0 || !pending.isDone() || !usable()) return previous;
        pending = null;
        Object[] ready = columns;
        columns = previous;
        return ready;
    }
}
