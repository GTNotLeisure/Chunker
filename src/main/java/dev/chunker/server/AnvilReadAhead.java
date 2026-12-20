package dev.chunker.server;

import java.io.DataInputStream;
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

import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.RegionFileCache;

import com.gtnewhorizons.postea.utility.ChunkFixerUtility;

import dev.chunker.Chunker;
import dev.chunker.area.ChunkPos;
import dev.chunker.integration.Mods;
import dev.chunker.storage.ChunkMetadata;
import dev.chunker.storage.Regions;
import dev.chunker.terrain.Snapshots;
import dev.chunker.terrain.TerrainFrame;

public class AnvilReadAhead implements AutoCloseable {

    private static final int CAPACITY = 64;
    private static final int LIFETIME = 4;
    private static final int WORKERS = 2;
    private static final long UNKNOWN_REVISION = -1;

    private record Key(WorldServer world, ChunkPos pos) {}

    private record Prepared(Chunk chunk, Supplier<TerrainFrame> staged) {

        private static final Prepared POPULATED = new Prepared(null, null);

        private TerrainFrame capture() {
            return staged == null ? Snapshots.capture(chunk) : staged.get();
        }
    }

    private record Pending(AnvilChunkLoader loader, int tick, FutureTask<Prepared> read) {}

    private enum Request {
        CHUNK,
        FRAME,
        POPULATION
    }

    private static class ReaderThread extends Thread {

        private final ChunkMetadata.Probe buffer = new ChunkMetadata.Probe();
        private Key checking;
        private AnvilChunkLoader source;
        private long revision;
        private boolean complete;

        private ReaderThread(Runnable work) {
            super(work, "Chunker Anvil reader");
            setDaemon(true);
        }

        private Prepared check(Key key, AnvilChunkLoader loader, long currentRevision) throws IOException {
            var pos = key.pos();
            if (!exists(loader, pos)) return null;
            checking = key;
            source = loader;
            revision = currentRevision;
            complete = false;
            try {
                var data = loader.loadChunk__Async(key.world(), pos.x(), pos.z());
                if (data == null) return complete ? Prepared.POPULATED : null;
                // If loadChunk__Async returned a Chunk, a pending save or custom loader took the normal Forge path
                // instead of our stream probe.
                return data[0] instanceof Chunk chunk && chunk.isAtLocation(pos.x(), pos.z())
                    && chunk.isTerrainPopulated ? new Prepared(chunk, null) : null;
            } finally {
                checking = null;
                source = null;
            }
        }
    }

    public static DataInputStream inspect(AnvilChunkLoader loader, World world, int x, int z, DataInputStream input)
        throws IOException {
        if (input == null || !(Thread.currentThread() instanceof ReaderThread reader) || reader.source != loader)
            return input;
        var key = reader.checking;
        if (key == null || key.world() != world
            || key.pos()
                .x() != x
            || key.pos()
                .z() != z)
            return input;
        reader.checking = null;
        try (input) {
            reader.complete = reader.buffer.complete(input, x, z, reader.revision);
        }
        // Consume the stream for this speculative probe only; if the check is inconclusive, a full read will run on
        // demand.
        return null;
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
        request(world, pos, Request.CHUNK);
    }

    public void requestFrame(WorldServer world, ChunkPos pos) {
        request(world, pos, Request.FRAME);
    }

    public void requestPopulation(WorldServer world, ChunkPos pos) {
        request(world, pos, revision == UNKNOWN_REVISION ? Request.CHUNK : Request.POPULATION);
    }

    private void request(WorldServer world, ChunkPos pos, Request request) {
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
                if (request == Request.POPULATION && Thread.currentThread() instanceof ReaderThread reader)
                    return reader.check(key, loader, revision);
                var chunk = load(world, pos, loader);
                // Drop the result if an intervening save or synchronous read invalidated this request while loading.
                if (chunk == null || !chunk.isTerrainPopulated || !pending.containsKey(key)) return null;
                return new Prepared(chunk, request == Request.FRAME ? Snapshots.stage(chunk, sky) : null);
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
        return ready != null && ready.chunk() != null ? ready.chunk() : load(world, pos, loader);
    }

    public boolean takePopulated(WorldServer world, ChunkPos pos) {
        var ready = takeUnloaded(world, pos);
        if (ready == Prepared.POPULATED) populationHits++;
        return ready != null;
    }

    public TerrainFrame takeFrame(WorldServer world, ChunkPos pos) {
        var ready = takeUnloaded(world, pos);
        return ready == null || ready.chunk() == null ? null : ready.capture();
    }

    private Prepared takeUnloaded(WorldServer world, ChunkPos pos) {
        if (pending.isEmpty()) return null;
        var provider = world.theChunkProviderServer;
        if (!(provider.currentChunkLoader instanceof AnvilChunkLoader loader) || provider.chunkExists(pos.x(), pos.z()))
            return null;
        return take(world, pos, loader);
    }

    private static boolean exists(AnvilChunkLoader loader, ChunkPos pos) throws IOException {
        var path = Regions.file(
            loader.chunkSaveLocation.toPath()
                .resolve("region"),
            pos.x(),
            pos.z());
        // RegionFileCache creates missing region files even on reads, so check on disk first to avoid creating empty
        // files.
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class);
        } catch (NoSuchFileException missing) {
            return false;
        }
        if (!attributes.isRegularFile()) throw new IOException("Expected an Anvil region file at " + path);
        long length = attributes.size();
        if (length < Regions.HEADER || length % Regions.SECTOR != 0) {
            // File attributes can lag behind a recent write, so confirm the size through an open channel before
            // rejecting the region.
            try (var channel = Files.newByteChannel(path)) {
                length = channel.size();
            }
            if (length < Regions.HEADER || length % Regions.SECTOR != 0)
                throw new IOException("Incomplete Anvil region " + path);
        }
        return true;
    }

    // Performs Forge's stage-one chunk deserialization only; registration, entities, and population stay on the server
    // thread.
    public static Chunk load(WorldServer world, ChunkPos pos, AnvilChunkLoader loader) throws IOException {
        if (!exists(loader, pos)) return null;
        Object[] data = loader.loadChunk__Async(world, pos.x(), pos.z());
        if (data == null) {
            // Some Anvil loaders return null for both missing chunks and read failures, so distinguish them via the
            // region index.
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
            // Discard speculative read failures so the caller falls back to a normal synchronous read with standard
            // error handling.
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
        // Wait for any in-progress Anvil reads to finish, since cancelling futures cannot stop a read already inside
        // the loader.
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
