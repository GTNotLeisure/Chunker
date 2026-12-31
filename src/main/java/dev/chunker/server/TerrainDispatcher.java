package dev.chunker.server;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import net.minecraft.world.WorldServer;
import net.minecraft.world.gen.ChunkProviderServer;

import dev.chunker.Chunker;
import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.TerrainPreparation.Windowed;
import dev.chunker.worldgen.GenerationWindow;

/**
 * The server resolves dependencies in traversal order. A populated target needs its own chunk
 * and the three southeast corners. Planning must never load a chunk or advance a checkpoint.
 */
public class TerrainDispatcher implements AutoCloseable {

    private static final int THREADS = Math.min(
        4,
        Math.max(
            1,
            Runtime.getRuntime()
                .availableProcessors() / 3));
    private static final int WINDOW = THREADS + 2;
    private static final int IDLE_TICKS = 40;

    private static class Window {

        private final Windowed source;
        private int idle;

        private Window(Windowed source) {
            this.source = source;
        }
    }

    private final Map<WorldServer, Window> active = new IdentityHashMap<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
        THREADS,
        THREADS,
        15,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(2 * WINDOW),
        task -> {
            var thread = new Thread(task, "Chunker generation worker");
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });

    public TerrainDispatcher() {
        workers.allowCoreThreadTimeOut(true);
    }

    public boolean prepare(WorldServer world, ChunkPos center, IntFunction<ChunkPos> following, Windowed source) {
        return prepare(world, GenerationWindow.collect(world, center, following), source);
    }

    public boolean prepare(WorldServer world, GenerationWindow pending, Windowed source) {
        var provider = world.theChunkProviderServer;
        if (world.getClass() != WorldServer.class || provider.getClass() != ChunkProviderServer.class) {
            release(world);
            return false;
        }
        var window = active.get(world);
        if (window == null || window.source != source) {
            release(world);
            window = new Window(source);
            active.put(world, window);
        }
        window.idle = 0;
        var terrain = pending.terrain();
        var required = terrain.size() > WINDOW ? terrain.subList(0, WINDOW) : terrain;
        if (source.prepareWindow(provider.currentChunkProvider, required, workers)) return true;
        release(world);
        return false;
    }

    // Includes players who close the last stream and traversals that switch to stored chunks.
    public void tick() {
        if (active.isEmpty()) return;
        var iterator = active.values()
            .iterator();
        while (iterator.hasNext()) {
            var window = iterator.next();
            if (++window.idle < IDLE_TICKS) continue;
            iterator.remove();
            retire(window.source);
        }
    }

    public void release(int dimension) {
        for (var world : new ArrayList<>(active.keySet())) {
            if (world.provider.dimensionId == dimension) release(world);
        }
    }

    public void release(WorldServer world) {
        var window = active.remove(world);
        if (window != null) retire(window.source);
    }

    private static void retire(Windowed source) {
        try {
            source.releaseWindow();
        } catch (RuntimeException | LinkageError error) {
            Chunker.LOG.warn("Failed to retire optional terrain work", error);
        }
    }

    public void clear() {
        for (var world : new ArrayList<>(active.keySet())) release(world);
    }

    @Override
    public void close() {
        clear();
        workers.shutdownNow();
    }
}
