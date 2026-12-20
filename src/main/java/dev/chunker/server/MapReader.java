package dev.chunker.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;
import java.util.zip.Deflater;

import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.RegionFileCache;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import dev.chunker.Chunker;
import dev.chunker.area.ChunkPos;
import dev.chunker.storage.Regions;
import dev.chunker.terrain.MapSurface;
import dev.chunker.terrain.Snapshots;

public class MapReader implements AutoCloseable {

    private record Key(AnvilChunkLoader loader, ChunkPos pos) {}

    private volatile Cache<Key, FutureTask<byte[]>> shared;
    private volatile Cache<Key, FutureTask<byte[]>> recent;
    private final ArrayBlockingQueue<MapSurface> reusable = new ArrayBlockingQueue<>(32);
    private int maintenance;
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();
    private final AtomicLong errors = new AtomicLong();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
        2,
        2,
        15,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(64),
        ReaderThread::new);

    public record Region(ChunkPos pos, BitSet slots) {}

    public record Tile(ChunkPos pos, byte[] data) {}

    public MapReader() {
        workers.allowCoreThreadTimeOut(true);
    }

    private static class ReaderThread extends Thread {

        private final Deflater encoder = new Deflater(Deflater.BEST_SPEED);
        private final MapSurface scratch = new MapSurface();

        private ReaderThread(Runnable work) {
            super(work, "Chunker map reader");
            setDaemon(true);
            setPriority(Thread.NORM_PRIORITY - 1);
        }

        @Override
        public void run() {
            try {
                super.run();
            } finally {
                encoder.end();
            }
        }
    }

    private static byte[] encode(MapSurface surface) {
        if (Thread.currentThread() instanceof ReaderThread reader) return surface.encode(reader.encoder);
        // Callers outside the worker pool allocate a temporary Deflater and close it immediately after encoding.
        var temporary = new Deflater(Deflater.BEST_SPEED);
        try {
            return surface.encode(temporary);
        } finally {
            temporary.end();
        }
    }

    public Future<byte[]> compress(MapSurface surface) {
        return submit(() -> encode(surface));
    }

    public void subscribers(int count) {
        if (count < 2) shared = null;
        else if (shared == null) shared = CacheBuilder.newBuilder()
            .maximumSize(Regions.SLOTS)
            .expireAfterAccess(10, TimeUnit.SECONDS)
            .build();
        if (count == 0) {
            if (recent != null) {
                recent = null;
                reusable.clear();
            }
        } else if (recent == null) recent = CacheBuilder.newBuilder()
            .maximumSize(512)
            .expireAfterWrite(5, TimeUnit.SECONDS)
            .build();
        // Periodically clean up expired entries so cached surfaces are released even when readers are idle.
        if (++maintenance >= 20) {
            maintenance = 0;
            if (recent != null) recent.cleanUp();
            if (shared != null) shared.cleanUp();
        }
    }

    public void invalidate(WorldServer world, ChunkPos pos) {
        if (!(world.theChunkProviderServer.currentChunkLoader instanceof AnvilChunkLoader loader)) return;
        var key = new Key(loader, pos);
        var readers = shared;
        if (readers != null) readers.invalidate(key);
        var cache = recent;
        if (cache != null) cache.invalidate(key);
    }

    public void queued(WorldServer world, Chunk chunk) {
        var cache = recent;
        if (cache == null || !(world.theChunkProviderServer.currentChunkLoader instanceof AnvilChunkLoader loader))
            return;
        var pos = new ChunkPos(chunk.xPosition, chunk.zPosition);
        try {
            // Wrap encoding in a shared FutureTask so only the first reader encodes the detached surface and others
            // reuse the bytes.
            var surface = Snapshots.map(chunk, reusable.poll());
            cache.put(new Key(loader, pos), new FutureTask<>(() -> {
                try {
                    return encode(surface);
                } finally {
                    if (recent == cache) reusable.offer(surface);
                }
            }));
        } catch (RuntimeException | LinkageError error) {
            // Never let a map snapshot failure interrupt chunk saving; readers will fall back to loading from Anvil.
            report(pos, error);
        }
    }

    public <T> Future<T> submit(Callable<T> work) {
        try {
            return workers.submit(work);
        } catch (RejectedExecutionException busy) {
            return null;
        }
    }

    public static ArrayDeque<ChunkPos> list(Path directory, ChunkPos center) throws IOException {
        var regions = new ArrayList<ChunkPos>();
        if (Files.notExists(directory)) return new ArrayDeque<>();
        for (var file : Regions.list(directory)) {
            try {
                var region = ChunkPos.fromRegion(
                    file.getFileName()
                        .toString());
                if (Math.abs((long) region.x()) <= (ChunkPos.LIMIT >> 5) + 1
                    && Math.abs((long) region.z()) <= (ChunkPos.LIMIT >> 5) + 1) regions.add(region);
            } catch (IllegalArgumentException ignored) {
                // Skip files whose names do not match valid Minecraft region coordinates.
            }
        }
        regions.sort(Comparator.comparingLong(region -> region.distanceSquared(center.x(), center.z())));
        return new ArrayDeque<>(regions);
    }

    public Region index(Path directory, ChunkPos region) {
        var saved = new BitSet(Regions.SLOTS);
        try {
            var header = Regions.header(Regions.file(directory, region.x() << 5, region.z() << 5));
            for (int i = 0; i < Regions.SLOTS; i++) {
                if (header.getInt() != 0 && Regions.position(region, i)
                    .valid()) saved.set(i);
            }
        } catch (IOException error) {
            report(region, error);
        }
        return new Region(region, saved);
    }

    public List<Tile> read(WorldServer world, AnvilChunkLoader loader, List<ChunkPos> positions, boolean live,
        BooleanSupplier active) throws InterruptedException {
        var tiles = new ArrayList<Tile>(positions.size());
        var lock = lifecycle.readLock();
        for (var pos : positions) {
            lock.lock();
            try {
                if (!active.getAsBoolean()) break;
                var data = read(world, loader, pos, live);
                if (data != null || live) tiles.add(new Tile(pos, data));
            } catch (IOException | ExecutionException | RuntimeException | LinkageError error) {
                tiles.add(new Tile(pos, null));
                report(pos, error);
            } finally {
                lock.unlock();
            }
        }
        return tiles;
    }

    private byte[] read(WorldServer world, AnvilChunkLoader loader, ChunkPos pos, boolean live)
        throws IOException, InterruptedException, ExecutionException {
        var key = new Key(loader, pos);
        if (live) {
            var snapshots = recent;
            var task = snapshots == null ? null : snapshots.getIfPresent(key);
            if (task == null) return load(world, loader, pos);
            // Verify the chunk is actually written to the region file, since a save event can fire before the writer
            // flushes the slot.
            var directory = loader.chunkSaveLocation.toPath()
                .resolve("region");
            if (!Files.isRegularFile(Regions.file(directory, pos.x(), pos.z()))
                || !RegionFileCache.createOrLoadRegionFile(loader.chunkSaveLocation, pos.x(), pos.z())
                    .isChunkSaved(pos.x() & 31, pos.z() & 31))
                return null;
            task.run();
            try {
                var data = task.get();
                return snapshots.getIfPresent(key) == task ? data : null;
            } catch (ExecutionException failed) {
                snapshots.asMap()
                    .remove(key, task);
                throw failed;
            }
        }
        var cache = shared;
        if (cache == null) return load(world, loader, pos);
        var task = new FutureTask<>(() -> load(world, loader, pos));
        var existing = cache.asMap()
            .putIfAbsent(key, task);
        if (existing != null) return existing.get();
        // Run the task inline on the winning worker thread rather than nesting tasks or retaining a Chunk past
        // compression.
        byte[] data = null;
        try {
            task.run();
            data = task.get();
            return data;
        } finally {
            if (data == null) cache.asMap()
                .remove(key, task);
        }
    }

    private static byte[] load(WorldServer world, AnvilChunkLoader loader, ChunkPos pos) throws IOException {
        var chunk = AnvilReadAhead.load(world, pos, loader);
        if (chunk == null) throw new IOException("Missing saved chunk at " + pos);
        if (!chunk.isTerrainPopulated || chunk.isChunkLoaded) return null;
        var scratch = Thread.currentThread() instanceof ReaderThread reader ? reader.scratch : null;
        return encode(Snapshots.map(chunk, scratch));
    }

    private void report(ChunkPos pos, Throwable error) {
        long count = errors.incrementAndGet();
        if (count == 1 || count % 100 == 0)
            Chunker.LOG.warn("Map read failed at " + pos + " (" + count + " errors)", error);
    }

    public void barrier() {
        var lock = lifecycle.writeLock();
        lock.lock();
        shared = null;
        recent = null;
        reusable.clear();
        lock.unlock();
    }

    @Override
    public void close() {
        workers.shutdown();
        barrier();
    }
}
