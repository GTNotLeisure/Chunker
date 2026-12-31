package dev.chunker.server;

import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;

import com.gtnewhorizons.postea.utility.ChunkFixerUtility;

import dev.chunker.Chunker;
import dev.chunker.api.worldgen.ChunkStatus;
import dev.chunker.area.ChunkPos;
import dev.chunker.integration.Mods;
import dev.chunker.storage.ChunkMetadata;
import dev.chunker.terrain.Snapshots;
import dev.chunker.terrain.TerrainFrame;

public class AnvilReadAhead implements AutoCloseable {

    private static final int CAPACITY = 64;
    private static final int LIFETIME = 4;
    private static final int WORKERS = 2;
    private static final long UNKNOWN_REVISION = -1;

    private record Key(WorldServer world, ChunkPos pos) {}

    private record Pending(AnvilChunkLoader loader, int tick, FutureTask<AnvilInput> read) {}

    private static class ReaderThread extends Thread {

        private final ChunkMetadata.Probe buffer = new ChunkMetadata.Probe();

        private ReaderThread(Runnable work) {
            super(work, "Chunker Anvil reader");
            setDaemon(true);
        }
    }

    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();
    private final ConcurrentHashMap<Key, Pending> pending = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
        WORKERS,
        WORKERS,
        0L,
        TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(CAPACITY),
        ReaderThread::new);
    private int tick;
    private long hits;
    private long populationHits;
    private final long revision = currentRevision();

    private static long currentRevision() {
        if (!Mods.POSTEA.isModLoaded()) return ChunkMetadata.NO_REVISION;
        try {
            // Query Postea's migration code up front so old worlds are not misclassified as already updated.
            int code = ChunkFixerUtility.POSTEA_UPDATE_CODE;
            return ChunkFixerUtility.hasChunkBeenUpdated(code) ? code : UNKNOWN_REVISION;
        } catch (LinkageError | RuntimeException error) {
            Chunker.LOG.warn("Could not verify the chunk migration revision. Using full Anvil reads.", error);
            return UNKNOWN_REVISION;
        }
    }

    public long hits() {
        return hits;
    }

    public long populationHits() {
        return populationHits;
    }

    public void request(WorldServer world, ChunkPos pos) {
        request(world, pos, false);
    }

    public void requestFrame(WorldServer world, ChunkPos pos) {
        request(world, pos, false);
    }

    public void requestPopulation(WorldServer world, ChunkPos pos) {
        request(world, pos, revision != UNKNOWN_REVISION);
    }

    private void request(WorldServer world, ChunkPos pos, boolean population) {
        if (pending.size() >= CAPACITY || workers.isShutdown()) return;
        var provider = world.theChunkProviderServer;
        if (!(provider.currentChunkLoader instanceof AnvilChunkLoader loader)
            || loader.getClass() != AnvilChunkLoader.class
            || provider.chunkExists(pos.x(), pos.z())) return;
        var key = new Key(world, pos);
        if (pending.containsKey(key) || AnvilInput.unwritten(world, loader, pos)) return;
        var directory = loader.chunkSaveLocation;
        var lock = lifecycle.readLock();
        long expected = revision;
        var read = new FutureTask<AnvilInput>(() -> {
            var probe = population && Thread.currentThread() instanceof ReaderThread reader ? reader.buffer : null;
            return AnvilInput.read(directory, pos, probe, expected);
        }) {

            @Override
            public void run() {
                lock.lock();
                try {
                    super.run();
                } finally {
                    lock.unlock();
                }
            }
        };
        var entry = new Pending(loader, tick, read);
        if (pending.putIfAbsent(key, entry) != null) return;
        try {
            workers.execute(read);
        } catch (RejectedExecutionException saturated) {
            pending.remove(key, entry);
        }
    }

    /** Plan storage and terrain together, without treating an outstanding read as a disk hit. */
    public ChunkStatus persisted(WorldServer world, ChunkPos pos) {
        var entry = pending.get(new Key(world, pos));
        if (entry == null) {
            requestPopulation(world, pos);
            return ChunkStatus.EMPTY;
        }
        if (entry.loader() != world.theChunkProviderServer.currentChunkLoader) return ChunkStatus.EMPTY;
        var ready = completed(entry);
        if (ready == null || ready.vacant()) return ChunkStatus.EMPTY;
        return ready.populated() ? ChunkStatus.FEATURES : ChunkStatus.TERRAIN;
    }

    public Chunk read(WorldServer world, ChunkPos pos, AnvilChunkLoader loader, boolean target) throws IOException {
        // Neighbor verification may reuse an empty slot or raw payload. Preserve a populated
        // marker for the target's own scan if no load event invalidates it first.
        if (!target && !pending.isEmpty()) {
            var entry = pending.get(new Key(world, pos));
            var hint = entry == null ? null : completed(entry);
            if (hint != null && hint.populated()) return load(world, pos, loader);
        }
        return AnvilInput.load(world, pos, loader, take(world, pos, loader, false));
    }

    public boolean takePopulated(WorldServer world, ChunkPos pos) {
        var provider = world.theChunkProviderServer;
        if (pending.isEmpty() || !(provider.currentChunkLoader instanceof AnvilChunkLoader loader)
            || provider.chunkExists(pos.x(), pos.z())) return false;
        var ready = take(world, pos, loader, true);
        if (ready == null || AnvilInput.unwritten(world, loader, pos)) return false;
        populationHits++;
        return true;
    }

    public TerrainFrame takeFrame(WorldServer world, ChunkPos pos) {
        var provider = world.theChunkProviderServer;
        if (pending.isEmpty() || !(provider.currentChunkLoader instanceof AnvilChunkLoader loader)
            || provider.chunkExists(pos.x(), pos.z())) return null;
        var ready = take(world, pos, loader, false);
        if (ready == null || ready.vacant() || ready.populated()) return null;
        try {
            var chunk = AnvilInput.load(world, pos, loader, ready);
            return chunk != null && chunk.isTerrainPopulated ? Snapshots.capture(chunk) : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    public static Chunk load(WorldServer world, ChunkPos pos, AnvilChunkLoader loader) throws IOException {
        return AnvilInput.load(world, pos, loader, null);
    }

    private static AnvilInput completed(Pending entry) {
        var read = entry.read();
        if (!read.isDone() || read.isCancelled()) return null;
        try {
            return read.get();
        } catch (ExecutionException | CancellationException ignored) {
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread()
                .interrupt();
            return null;
        }
    }

    private AnvilInput take(WorldServer world, ChunkPos pos, AnvilChunkLoader loader, boolean population) {
        if (pending.isEmpty()) return null;
        var key = new Key(world, pos);
        var entry = pending.get(key);
        if (entry == null) return null;
        var result = entry.loader() == loader ? completed(entry) : null;
        if (population && (result == null || !result.populated())) return null;
        if (!pending.remove(key, entry)) return null;
        if (result == null) discard(entry);
        else hits++;
        return result;
    }

    public void invalidate(WorldServer world, Chunk chunk) {
        if (!pending.isEmpty()) discard(pending.remove(new Key(world, new ChunkPos(chunk.xPosition, chunk.zPosition))));
    }

    public void clear(int dimension) {
        pending.forEach(
            (key, entry) -> {
                if (key.world().provider.dimensionId == dimension && pending.remove(key, entry)) discard(entry);
            });
    }

    public void unload(int dimension) {
        clear(dimension);
        // Drain file reads already running when their claims were cancelled.
        var barrier = lifecycle.writeLock();
        barrier.lock();
        barrier.unlock();
    }

    public void tick() {
        tick++;
        if (pending.isEmpty()) return;
        pending.forEach(
            (key, entry) -> { if (tick - entry.tick() >= LIFETIME && pending.remove(key, entry)) discard(entry); });
    }

    private void discard(Pending entry) {
        if (entry != null && !entry.read()
            .isDone()) {
            entry.read()
                .cancel(false);
            workers.remove(entry.read());
        }
    }

    @Override
    public void close() {
        pending.values()
            .forEach(this::discard);
        pending.clear();
        workers.shutdown();
        try {
            if (!workers.awaitTermination(5, TimeUnit.SECONDS)) {
                Chunker.LOG.warn("Anvil readers still active at shutdown");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread()
                .interrupt();
        }
    }
}
