package dev.chunker.terrain;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Predicate;
import java.util.function.Supplier;

import dev.chunker.area.ChunkPos;

/**
 * A manager-local window of isolated generators. Only the server owns the slots and advances the
 * window. Workers can mutate only their detached output. A retired job keeps its slot until both
 * branches finish, even when a different request immediately claims the same coordinates.
 */
public class TerrainPipeline<T extends TerrainPipeline.Worker> {

    public interface Worker {

        void sampleBiomes(int x, int z);

        void buildTerrain(int x, int z);

        void findOrigins(int x, int z);
    }

    // Terrain is needed before surface replacement. A late origin probe may finish privately,
    // but its buffers remain leased and the owner must use the native map pass instead.
    public record Terrain<T extends Worker> (T worker, boolean originsReady) {}

    private static class Job {

        private final ChunkPos pos;
        private volatile boolean retired;
        private CompletableFuture<Void> terrain;
        private CompletableFuture<Void> origins;

        private final boolean externalOrigins;

        private Job(ChunkPos pos, boolean externalOrigins) {
            this.pos = pos;
            this.externalOrigins = externalOrigins;
        }

        private void submit(Worker worker, Executor executor) {
            try {
                terrain = CompletableFuture.runAsync(() -> {
                    if (retired) return;
                    worker.sampleBiomes(pos.x(), pos.z());
                    if (!retired) worker.buildTerrain(pos.x(), pos.z());
                }, executor);
                // A provider may obtain the shared structure reference plan at its original map hook.
                if (externalOrigins) {
                    origins = CompletableFuture.completedFuture(null);
                    return;
                }
                // Origin probes depend on the seed and position, never on the terrain arrays.
                origins = CompletableFuture
                    .runAsync(() -> { if (!retired) worker.findOrigins(pos.x(), pos.z()); }, executor);
            } catch (RejectedExecutionException saturated) {
                // The first branch may have started before the second was rejected.
                retired = true;
            }
        }

        private boolean finished() {
            return (terrain == null || terrain.isDone()) && (origins == null || origins.isDone());
        }

        private boolean failed() {
            return terrain != null && terrain.isCompletedExceptionally()
                || origins != null && origins.isCompletedExceptionally();
        }
    }

    private static class Slot<T> {

        private final T worker;
        private Job job;

        private Slot(T worker) {
            this.worker = worker;
        }
    }

    private final List<Slot<T>> slots = new ArrayList<>();
    private final Supplier<T> factory;
    private final Thread owner = Thread.currentThread();
    private boolean failed;

    public TerrainPipeline(Supplier<T> factory) {
        this.factory = factory;
    }

    // Positions are already ordered by first use. Reuse overlapping corners before assigning idle slots.
    public boolean schedule(List<ChunkPos> required, Executor executor) {
        return schedule(required, executor, ignored -> false);
    }

    public boolean schedule(List<ChunkPos> required, Executor executor, Predicate<ChunkPos> externalOrigins) {
        if (failed || Thread.currentThread() != owner) return false;
        for (var slot : slots) {
            var job = slot.job;
            if (job == null) continue;
            if (job.failed()) {
                failed = true;
                clear();
                return false;
            }
            if (!required.contains(job.pos)) job.retired = true;
            if (job.retired && job.finished()) slot.job = null;
        }
        for (var pos : required) {
            if (find(pos.x(), pos.z()) != null) continue;
            var slot = available(required.size());
            if (slot == null) break;
            slot.job = new Job(pos, externalOrigins.test(pos));
            slot.job.submit(slot.worker, executor);
            if (slot.job.retired) break;
        }
        return true;
    }

    private Slot<T> available(int limit) {
        for (var slot : slots) if (slot.job == null) return slot;
        if (slots.size() >= limit) return null;
        var slot = new Slot<>(factory.get());
        slots.add(slot);
        return slot;
    }

    private Slot<T> find(int x, int z) {
        if (Thread.currentThread() != owner) return null;
        for (var slot : slots) {
            var job = slot.job;
            if (job != null && !job.retired && job.pos.x() == x && job.pos.z() == z) return slot;
        }
        return null;
    }

    public boolean ready(int x, int z) {
        var slot = find(x, z);
        return slot != null && slot.job.finished() && !slot.job.failed();
    }

    // The owner must finish copying before scheduling another window. A late result is never installed.
    public T take(int x, int z) {
        var result = takeTerrain(x, z);
        return result != null && result.originsReady() ? result.worker() : null;
    }

    public Terrain<T> takeTerrain(int x, int z) {
        var slot = find(x, z);
        if (slot == null) return null;
        var job = slot.job;
        boolean originsReady = job.origins.isDone();
        if (!job.terrain.isDone() || job.failed()) {
            job.retired = true;
            return null;
        }
        if (originsReady) slot.job = null;
        else job.retired = true;
        return new Terrain<>(slot.worker, originsReady && !job.externalOrigins);
    }

    public void clear() {
        if (Thread.currentThread() != owner) return;
        for (var slot : slots) if (slot.job != null) slot.job.retired = true;
        slots.clear();
    }
}
