package dev.chunker.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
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
import dev.chunker.storage.ChunkMetadata;
import dev.chunker.storage.Regions;
import dev.chunker.terrain.MapSurface;
import dev.chunker.terrain.Snapshots;

public class MapReader implements AutoCloseable {

    private record Key(AnvilChunkLoader loader, ChunkPos pos) {}

    private static final int MAX_INPUTS = 64;
    private static final long DECODE_NANOS = 2_000_000;

    private record Decode(WorldServer world, Key key, Future<AnvilInput> input, CompletableFuture<byte[]> result,
        BooleanSupplier active) {}

    private final Thread owner = Thread.currentThread();
    private final ArrayDeque<Decode> decoding = new ArrayDeque<>();
    private volatile Cache<Key, CompletableFuture<byte[]>> shared;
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
            while (!decoding.isEmpty()) {
                var item = decoding.removeFirst();
                item.result()
                    .complete(null);
                item.input()
                    .cancel(false);
            }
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
        for (var item : decoding) {
            if (key.equals(item.key())) item.result()
                .complete(null);
        }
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
        return list(directory, center, () -> true);
    }

    public static ArrayDeque<ChunkPos> list(Path directory, ChunkPos center, BooleanSupplier active)
        throws IOException {
        var regions = new ArrayList<ChunkPos>();
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return new ArrayDeque<>();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException(directory.toString());
        // A replaced subscription can be cancelled even while enumerating a very large save.
        try (var files = Files.newDirectoryStream(directory, "r.*.*.mca")) {
            for (var file : files) {
                if (!active.getAsBoolean()) return new ArrayDeque<>();
                ChunkPos region;
                try {
                    region = ChunkPos.fromRegion(
                        file.getFileName()
                            .toString());
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                if (!region.validRegion()) continue;
                // The index will reopen the canonical name. Never resolve an alias to another file or a symlink.
                if (file.equals(Regions.file(directory, region.x() << 5, region.z() << 5))
                    && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) regions.add(region);
            }
        }
        regions.sort(
            Comparator.comparingLong((ChunkPos region) -> region.distanceSquared(center.x(), center.z()))
                .thenComparingInt(ChunkPos::x)
                .thenComparingInt(ChunkPos::z));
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

    /** Schedule a tile without waiting for file access or invoking any decoder on a map worker. */
    public Future<byte[]> request(WorldServer world, AnvilChunkLoader loader, ChunkPos pos, boolean live,
        BooleanSupplier active) {
        checkOwner();
        var key = new Key(loader, pos);
        var snapshots = recent;
        var snapshot = live && snapshots != null ? snapshots.getIfPresent(key) : null;
        var directory = loader.chunkSaveLocation;
        var lock = lifecycle.readLock();
        if (snapshot != null) {
            return submit(() -> {
                lock.lock();
                try {
                    if (recent != snapshots || snapshots.getIfPresent(key) != snapshot) return null;
                    var path = Regions.file(
                        directory.toPath()
                            .resolve("region"),
                        pos.x(),
                        pos.z());
                    if (!Files.isRegularFile(path)) return null;
                    var region = RegionFileCache.createOrLoadRegionFile(directory, pos.x(), pos.z());
                    synchronized (region) {
                        if (!region.isChunkSaved(pos.x() & 31, pos.z() & 31)) return null;
                    }
                    snapshot.run();
                    var bytes = snapshot.get();
                    return snapshots.getIfPresent(key) == snapshot ? bytes : null;
                } catch (ExecutionException | RuntimeException | LinkageError error) {
                    snapshots.asMap()
                        .remove(key, snapshot);
                    report(pos, error);
                    return null;
                } finally {
                    lock.unlock();
                }
            });
        }
        var cache = live ? null : shared;
        if (cache != null) {
            var previous = cache.getIfPresent(key);
            if (previous != null) return previous;
        }
        if (decoding.size() >= MAX_INPUTS) return null;
        var result = new CompletableFuture<byte[]>();
        boolean queued = AnvilInput.unwritten(world, loader, pos);
        Future<AnvilInput> input = queued ? CompletableFuture.completedFuture(null) : submit(() -> {
            lock.lock();
            try {
                return result.isDone() ? null : AnvilInput.read(directory, pos, null, ChunkMetadata.NO_REVISION);
            } finally {
                lock.unlock();
            }
        });
        if (input == null) return null;
        if (cache != null) {
            cache.put(key, result);
            result.whenComplete(
                (data, error) -> {
                    if (data == null) cache.asMap()
                        .remove(key, result);
                });
        }
        // A second viewer can own the same pending input after the first viewer unsubscribes.
        decoding.addLast(new Decode(world, key, input, result, cache == null ? active : () -> true));
        return result;
    }

    /** Decode at the original server boundary and send only a detached surface back to compression. */
    public void advance(BooleanSupplier allowWork) throws InterruptedException {
        checkOwner();
        if (decoding.isEmpty()) return;
        long until = System.nanoTime() + DECODE_NANOS;
        while (!decoding.isEmpty() && allowWork.getAsBoolean() && System.nanoTime() - until < 0) {
            var item = decoding.getFirst();
            var key = item.key();
            var result = item.result();
            if (result.isDone() || !item.active()
                .getAsBoolean() || item.world().theChunkProviderServer.currentChunkLoader != key.loader()) {
                decoding.removeFirst();
                result.complete(null);
                item.input()
                    .cancel(false);
                continue;
            }
            if (!item.input()
                .isDone()) break;
            decoding.removeFirst();
            try {
                AnvilInput ready;
                try {
                    ready = item.input()
                        .get();
                } catch (ExecutionException failed) {
                    ready = null;
                }
                var chunk = AnvilInput.load(item.world(), key.pos(), key.loader(), ready);
                if (chunk == null || !chunk.isTerrainPopulated || chunk.isChunkLoaded) {
                    result.complete(null);
                    continue;
                }
                var surface = Snapshots.map(chunk, reusable.poll());
                workers.execute(() -> {
                    try {
                        result.complete(encode(surface));
                    } catch (RuntimeException | LinkageError error) {
                        report(key.pos(), error);
                        result.complete(null);
                    } finally {
                        reusable.offer(surface);
                    }
                });
            } catch (InterruptedException interrupted) {
                result.complete(null);
                throw interrupted;
            } catch (IOException | RuntimeException | LinkageError error) {
                result.complete(null);
                report(key.pos(), error);
            }
        }
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Map decoding requires the server thread");
    }

    private void report(ChunkPos pos, Throwable error) {
        long count = errors.incrementAndGet();
        if (count == 1 || count % 100 == 0)
            Chunker.LOG.warn("Map read failed at " + pos + " (" + count + " errors)", error);
    }

    public void barrier() {
        barrier(null);
    }

    public void barrier(WorldServer world) {
        var lock = lifecycle.writeLock();
        lock.lock();
        try {
            decoding.removeIf(item -> {
                if (world != null && item.world() != world) return false;
                item.result()
                    .complete(null);
                item.input()
                    .cancel(false);
                return true;
            });
            shared = null;
            recent = null;
            reusable.clear();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        workers.shutdown();
        barrier();
    }
}
