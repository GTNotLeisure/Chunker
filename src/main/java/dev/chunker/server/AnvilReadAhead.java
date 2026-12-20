package dev.chunker.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.RegionFileCache;

import dev.chunker.Chunker;
import dev.chunker.area.ChunkPos;
import dev.chunker.storage.Regions;
import dev.chunker.terrain.Snapshots;
import dev.chunker.terrain.TerrainFrame;

public class AnvilReadAhead implements AutoCloseable {

    private static final int CAPACITY = 64;
    private static final int LIFETIME = 4;
    private static final int WORKERS = 2;

    private record Key(WorldServer world, ChunkPos pos) {}

    private record Prepared(Chunk chunk, Supplier<TerrainFrame> staged) {

        private TerrainFrame capture() {
            return staged == null ? Snapshots.capture(chunk) : staged.get();
        }
    }

    private record Pending(AnvilChunkLoader loader, int tick, FutureTask<Prepared> read) {}

    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();
    private final ConcurrentHashMap<Key, Pending> pending = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
        WORKERS,
        WORKERS,
        0L,
        TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(CAPACITY),
        runnable -> {
            var thread = new Thread(runnable, "Chunker Anvil reader");
            thread.setDaemon(true);
            return thread;
        });
    private int tick;
    private long hits;

    public long hits() {
        return hits;
    }

    public void request(WorldServer world, ChunkPos pos) {
        request(world, pos, false);
    }

    public void requestFrame(WorldServer world, ChunkPos pos) {
        request(world, pos, true);
    }

    private void request(WorldServer world, ChunkPos pos, boolean frame) {
        if (pending.size() >= CAPACITY || workers.isShutdown()) return;
        var provider = world.theChunkProviderServer;
        if (!(provider.currentChunkLoader instanceof AnvilChunkLoader loader)
            || loader.getClass() != AnvilChunkLoader.class
            || provider.chunkExists(pos.x(), pos.z())) return;
        var key = new Key(world, pos);
        if (pending.containsKey(key)) return;
        boolean sky = !world.provider.hasNoSky;
        var read = new FutureTask<Prepared>(() -> {
            var lock = lifecycle.readLock();
            lock.lock();
            try {
                if (!pending.containsKey(key)) return null;
                var chunk = load(world, pos, loader);
                // An intervening save or synchronous read can retire the request while the loader is busy.
                if (chunk == null || !chunk.isTerrainPopulated || !pending.containsKey(key)) return null;
                return new Prepared(chunk, frame ? Snapshots.stage(chunk, sky) : null);
            } finally {
                lock.unlock();
            }
        });
        var entry = new Pending(loader, tick, read);
        pending.put(key, entry);
        try {
            workers.execute(read);
        } catch (RejectedExecutionException saturated) {
            pending.remove(key, entry);
        }
    }

    public Chunk read(WorldServer world, ChunkPos pos, AnvilChunkLoader loader, boolean target) throws IOException {
        var ready = target ? take(world, pos, loader) : null;
        return ready != null ? ready.chunk() : load(world, pos, loader);
    }

    public TerrainFrame takeFrame(WorldServer world, ChunkPos pos) {
        if (pending.isEmpty()) return null;
        var provider = world.theChunkProviderServer;
        if (!(provider.currentChunkLoader instanceof AnvilChunkLoader loader) || provider.chunkExists(pos.x(), pos.z()))
            return null;
        var ready = take(world, pos, loader);
        return ready == null ? null : ready.capture();
    }

    // Forge stage one only. Registration, entities and population stay on the server thread.
    private static Chunk load(WorldServer world, ChunkPos pos, AnvilChunkLoader loader) throws IOException {
        var path = Regions.file(
            loader.chunkSaveLocation.toPath()
                .resolve("region"),
            pos.x(),
            pos.z());
        // RegionFileCache creates absent regions even for reads. Avoid opening them in preview mode.
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class);
        } catch (NoSuchFileException missing) {
            return null;
        }
        if (!attributes.isRegularFile()) throw new IOException("Expected an Anvil region file at " + path);
        long length = attributes.size();
        if (length < Regions.HEADER || length % Regions.SECTOR != 0) {
            // Directory metadata can lag behind a writer. Verify against the open file before rejecting it.
            try (var channel = Files.newByteChannel(path)) {
                length = channel.size();
            }
            if (length < Regions.HEADER || length % Regions.SECTOR != 0)
                throw new IOException("Incomplete Anvil region " + path);
        }
        Object[] data = loader.loadChunk__Async(world, pos.x(), pos.z());
        if (data == null) {
            // Some Anvil implementations return null for both an empty slot and a failed read.
            if (RegionFileCache.createOrLoadRegionFile(loader.chunkSaveLocation, pos.x(), pos.z())
                .isChunkSaved(pos.x() & 31, pos.z() & 31)) throw new IOException("Unreadable Anvil chunk at " + pos);
            return null;
        }
        if (!(data[0] instanceof Chunk chunk) || !chunk.isAtLocation(pos.x(), pos.z()))
            throw new IOException("Misplaced Anvil chunk at " + pos);
        return chunk;
    }

    private Prepared take(WorldServer world, ChunkPos pos, AnvilChunkLoader loader) {
        if (pending.isEmpty()) return null;
        var entry = pending.remove(new Key(world, pos));
        if (entry == null) return null;
        if (entry.loader() != loader || !entry.read()
            .isDone()) {
            discard(entry);
            return null;
        }
        try {
            var result = entry.read()
                .get();
            if (result != null) hits++;
            return result;
        } catch (ExecutionException ignored) {
            // Repeat speculative failures through the authoritative read and its normal error handling.
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread()
                .interrupt();
            return null;
        }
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
        // Cancellation alone cannot stop an Anvil read that has already entered the loader.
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
