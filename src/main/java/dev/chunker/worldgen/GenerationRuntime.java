package dev.chunker.worldgen;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Function;

import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.IChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;

import dev.chunker.Chunker;
import dev.chunker.api.worldgen.ChunkPyramid;
import dev.chunker.api.worldgen.ChunkStatus;
import dev.chunker.api.worldgen.GenerationSeries;
import dev.chunker.api.worldgen.GenerationStep;
import dev.chunker.api.worldgen.GenerationWorld;
import dev.chunker.api.worldgen.PopulationRegion;
import dev.chunker.api.worldgen.WorldGenRegion;
import dev.chunker.area.ChunkPos;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.GeneratedChunk;

/** A registration snapshot belongs to one server. A live binding exists only on the calling server thread. */
public class GenerationRuntime implements AutoCloseable {

    private static final Map<String, GenerationStep<?>> REGISTRY = new LinkedHashMap<>();
    private static final Map<String, GenerationSeries<?, ?>> SERIES = new LinkedHashMap<>();
    private static final Map<GenerationStep<?>, Capture<?>> CAPTURES = new LinkedHashMap<>();
    private static final ThreadLocal<Window> ACTIVE = new ThreadLocal<>();
    private static volatile Object revision = new Object();
    private static final int CAPACITY = 2048;
    private static final int THREADS = Math.max(
        1,
        Math.min(
            4,
            Runtime.getRuntime()
                .availableProcessors() / 4));

    // The worker holds only the detached sequence, its inputs and a failure set. In particular
    // it never retains Window, which contains the live world and the current provider.
    private static class Sequence<T> {

        private final AtomicReferenceArray<T> slots;
        private volatile int consumed;
        private volatile boolean retired;

        private Sequence(int length) {
            slots = new AtomicReferenceArray<>(length);
        }

        private <I> void prepare(GenerationSeries<I, T> series, I snapshot, Set<GenerationSeries<?, ?>> disabled,
            int first, int stride) {
            if (retired || disabled.contains(series)) return;
            try {
                var cursor = series.open(snapshot);
                // A stateful series always has one lane. Indexed lanes skip without invoking the planner.
                int next = first;
                for (int i = 0; i < slots.length() && !retired; i++) {
                    if (i != next || i < consumed) cursor.skip();
                    else slots.set(i, cursor.next());
                    if (i == next) next += stride;
                }
            } catch (RuntimeException | LinkageError error) {
                if (!retired && disabled.add(series)) {
                    retired = true;
                    Chunker.LOG.warn("Disabling generation series {} for this world", series.id(), error);
                }
            }
        }

        private Optional<T> next() {
            int index = consumed++;
            if (consumed == slots.length()) retired = true;
            return Optional.ofNullable(slots.get(index));
        }
    }

    // The capture callback belongs to the server. The graph receives only its detached task.
    private record Capture<T> (GenerationStep<T> step, Function<Chunk, Function<WorldGenRegion, T>> factory,
        Function<PopulationRegion, Function<WorldGenRegion, T>> population) {

        private void prepare(Window window, Chunk chunk, ChunkPos position, GeneratedChunk binding,
            AtomicBoolean token) {
            var graph = window.graph;
            if (!graph.accepts(step)) return;
            graph.cancel(step, position);
            if (window.failedCaptures.contains(step)) return;
            var region = population == null ? null : new Region(window, chunk);
            try {
                var task = region == null ? factory.apply(chunk) : population.apply(region);
                if (task != null && binding.chunker$publication() == token
                    && token.get()
                    && window.valid(chunk.worldObj)
                    && (step.pyramid() == ChunkPyramid.LOADING || window.installed(chunk))) {
                    graph.submit(
                        step,
                        position,
                        task,
                        token,
                        region != null && region.visited != null ? region::valid : null);
                }
            } catch (RuntimeException | LinkageError failure) {
                if (window.failedCaptures.add(step))
                    Chunker.LOG.warn("Disabling chunk capture {} for this world", step.id(), failure);
            } finally {
                if (region != null) region.close();
            }
        }
    }

    // Only visited slots constrain the claim. Null means unobserved and ABSENT means a recorded miss.
    private static class Region implements PopulationRegion {

        private static final AtomicBoolean ABSENT = new AtomicBoolean();
        private final int x, z;
        private Window window;
        private Chunk center;
        private AtomicBoolean[] visited;
        private boolean stale;

        private Region(Window window, Chunk center) {
            this.window = window;
            this.center = center;
            x = center.xPosition;
            z = center.zPosition;
        }

        @Override
        public Chunk center() {
            if (window == null || ACTIVE.get() != window || !window.valid(center.worldObj))
                throw new IllegalStateException("Outside population capture");
            return center;
        }

        @Override
        public Optional<Chunk> chunk(int offsetX, int offsetZ) {
            var target = center();
            if (offsetX < -1 || offsetX > 1 || offsetZ < -1 || offsetZ > 1)
                throw new IndexOutOfBoundsException("Outside population region");
            if ((offsetX | offsetZ) == 0) return Optional.of(target);
            var neighbor = window.loaded(x + offsetX, z + offsetZ);
            var token = neighbor == null ? ABSENT : publication((GeneratedChunk) neighbor, false);
            if (visited == null) visited = new AtomicBoolean[9];
            int slot = 4 + offsetZ * 3 + offsetX;
            if (visited[slot] != null && visited[slot] != token) stale = true;
            visited[slot] = token;
            return Optional.ofNullable(neighbor);
        }

        private void close() {
            center = null;
            window = null;
        }

        private boolean valid() {
            var active = ACTIVE.get();
            if (active == null || stale) return false;
            for (int i = 0; i < visited.length; i++) {
                var token = visited[i];
                if (token == null) continue;
                var neighbor = active.loaded(x + i % 3 - 1, z + i / 3 - 1);
                if (neighbor == null ? token != ABSENT
                    : !token.get() || ((GeneratedChunk) neighbor).chunker$publication() != token) return false;
            }
            return true;
        }
    }

    private static AtomicBoolean publication(GeneratedChunk binding, boolean restore) {
        var token = binding.chunker$publication();
        if (token == null || !token.get() || restore) {
            if (token != null) token.set(false);
            token = new AtomicBoolean(true);
            binding.chunker$publication(token);
        }
        return token;
    }

    private static class Window {

        private final WorldServer world;
        private final IChunkProvider generator;
        private final IChunkLoader loader;
        private final GenerationGraph graph;
        private final List<Capture<?>> published = new ArrayList<>();
        private final List<Capture<?>> restoring = new ArrayList<>();
        private final List<Capture<?>> populating = new ArrayList<>();
        private final Set<GenerationStep<?>> failedCaptures = new HashSet<>();
        private final Object version;
        private final ThreadPoolExecutor workers;
        private final Set<GenerationSeries<?, ?>> series;
        private final Map<GenerationSeries<?, ?>, Sequence<?>> runs = new IdentityHashMap<>();
        private final Set<GenerationSeries<?, ?>> disabled = ConcurrentHashMap.newKeySet();
        private boolean closed;
        private int idle;

        private Window(WorldServer world, Object version, GenerationGraph graph, ThreadPoolExecutor workers,
            Set<GenerationSeries<?, ?>> series, List<Capture<?>> captures) {
            this.workers = workers;
            this.series = series;
            this.version = version;
            this.world = world;
            this.generator = world.theChunkProviderServer.currentChunkProvider;
            this.loader = world.theChunkProviderServer.currentChunkLoader;
            this.graph = graph;
            for (var capture : captures) {
                var step = capture.step();
                if (!graph.accepts(step)) continue;
                if (capture.population() != null) populating.add(capture);
                else if (step.pyramid() == ChunkPyramid.LOADING) restoring.add(capture);
                else published.add(capture);
            }
        }

        private boolean installed(Chunk chunk) {
            return chunk.isChunkLoaded && world.theChunkProviderServer.loadedChunkHashMap
                .getValueByKey(ChunkCoordIntPair.chunkXZ2Int(chunk.xPosition, chunk.zPosition)) == chunk;
        }

        private Chunk loaded(int x, int z) {
            if (x < -ChunkPos.LIMIT || x >= ChunkPos.LIMIT || z < -ChunkPos.LIMIT || z >= ChunkPos.LIMIT) return null;
            var entry = world.theChunkProviderServer.loadedChunkHashMap
                .getValueByKey(ChunkCoordIntPair.chunkXZ2Int(x, z));
            return entry instanceof Chunk chunk && chunk instanceof GeneratedChunk
                && chunk.worldObj == world
                && chunk.isChunkLoaded
                && chunk.xPosition == x
                && chunk.zPosition == z ? chunk : null;
        }

        private void capture(Chunk chunk, List<Capture<?>> captures) {
            if (captures.isEmpty() || !(chunk instanceof GeneratedChunk binding)) return;
            var pos = new ChunkPos(chunk.xPosition, chunk.zPosition);
            if (!pos.valid()) return;
            var token = publication(binding, captures == restoring);
            for (var capture : captures) {
                if (binding.chunker$publication() != token || !valid(chunk.worldObj)) break;
                capture.prepare(this, chunk, pos, binding, token);
            }
        }

        private void cancel(GenerationSeries<?, ?> series) {
            var run = runs.remove(series);
            if (run != null) run.retired = true;
        }

        private void retire() {
            for (var run : runs.values()) run.retired = true;
            runs.clear();
        }

        private void close() {
            retire();
            closed = true;
            graph.close();
        }

        private boolean valid(World current) {
            return !closed && version == revision
                && current == world
                && world.theChunkProviderServer.currentChunkProvider == generator
                && world.theChunkProviderServer.currentChunkLoader == loader;
        }
    }

    public static void invalidateAll() {
        revision = new Object();
    }

    public static synchronized void register(GenerationStep<?> step) {
        if (REGISTRY.putIfAbsent(step.id(), step) != null)
            throw new IllegalArgumentException("Duplicate generation step " + step.id());
    }

    public static synchronized <T> void capture(GenerationStep<T> step,
        Function<Chunk, Function<WorldGenRegion, T>> factory) {
        if (!step.requiresSnapshot() || REGISTRY.get(step.id()) != step
            || factory == null
            || CAPTURES.putIfAbsent(step, new Capture<>(step, factory, null)) != null)
            throw new IllegalArgumentException("Invalid or duplicate capture " + step.id());
    }

    public static synchronized <T> void capturePopulation(GenerationStep<T> step,
        Function<PopulationRegion, Function<WorldGenRegion, T>> factory) {
        if (step.pyramid() != ChunkPyramid.GENERATION || step.status() != ChunkStatus.FEATURES
            || !step.requiresSnapshot()
            || REGISTRY.get(step.id()) != step
            || factory == null
            || CAPTURES.putIfAbsent(step, new Capture<>(step, null, factory)) != null)
            throw new IllegalArgumentException("Invalid or duplicate population capture " + step.id());
    }

    private static synchronized List<Capture<?>> captures() {
        return List.copyOf(CAPTURES.values());
    }

    public static synchronized void registerSeries(GenerationSeries<?, ?> series) {
        if (SERIES.putIfAbsent(series.id(), series) != null)
            throw new IllegalArgumentException("Duplicate generation series " + series.id());
    }

    private static synchronized Set<GenerationSeries<?, ?>> seriesSnapshot() {
        return Set.copyOf(SERIES.values());
    }

    public static <I, T> boolean start(GenerationSeries<I, T> series, World world, I snapshot, int length) {
        var window = ACTIVE.get();
        if (window == null || !window.valid(world)
            || !ChunkAccess.generatingIn(world)
            || !window.series.contains(series)
            || length < 1
            || length > GenerationSeries.MAX_LENGTH) return false;
        window.cancel(series);
        var disabled = window.disabled;
        if (disabled.contains(series)) return false;
        var run = new Sequence<T>(length);
        try {
            int lanes = series.indexed() ? Math.min(THREADS, length) : 1;
            for (int lane = 0; lane < lanes; lane++) {
                int first = lane;
                window.workers.execute(() -> run.prepare(series, snapshot, disabled, first, lanes));
            }
        } catch (RejectedExecutionException saturated) {
            run.retired = true;
            return false;
        }
        window.runs.put(series, run);
        return true;
    }

    @SuppressWarnings("unchecked")
    public static <T> Optional<T> next(GenerationSeries<?, T> series, World world) {
        var window = ACTIVE.get();
        if (window == null || !window.valid(world) || !ChunkAccess.generatingIn(world)) return Optional.empty();
        // The registration object is the identity key and determines the result type.
        var run = (Sequence<T>) window.runs.get(series);
        if (run == null || run.retired || window.disabled.contains(series)) return Optional.empty();
        return run.next();
    }

    public static void cancel(GenerationSeries<?, ?> series, World world) {
        var window = ACTIVE.get();
        if (window != null && window.world == world) window.cancel(series);
    }

    private static synchronized List<GenerationStep<?>> snapshot() {
        return List.copyOf(REGISTRY.values());
    }

    public static boolean scheduled(GenerationStep<?> step, ChunkPos pos) {
        var window = ACTIVE.get();
        return window != null && window.valid(window.world) && window.graph.scheduled(step, pos);
    }

    /** Only provider-driven restores may open the read-only loading graph. */
    public static boolean restore(World world, AnvilChunkLoader loader, int x, int z) {
        var window = ACTIVE.get();
        return window != null && window.valid(world)
            && ChunkAccess.generatingIn(world)
            && loader != null
            && window.loader == loader
            && window.graph.restore(new ChunkPos(x, z));
    }

    public static void restore(AnvilChunkLoader loader, Chunk chunk) {
        if (!restore(chunk.worldObj, loader, chunk.xPosition, chunk.zPosition)) return;
        var window = ACTIVE.get();
        window.capture(chunk, window.restoring);
    }

    public static void publish(Chunk chunk) {
        var window = ACTIVE.get();
        if (window == null || window.published.isEmpty()
            || !window.valid(chunk.worldObj)
            || !ChunkAccess.generatingIn(chunk.worldObj)
            || !window.installed(chunk)) return;
        window.capture(chunk, window.published);
    }

    public static void populate(ChunkProviderServer provider, Chunk chunk, int x, int z) {
        var window = ACTIVE.get();
        if (window == null || window.populating.isEmpty()
            || chunk == null
            || window.world.theChunkProviderServer != provider
            || !window.valid(chunk.worldObj)
            || !ChunkAccess.generatingIn(chunk.worldObj)
            || chunk.isTerrainPopulated
            || window.loaded(x, z) != chunk) return;
        window.capture(chunk, window.populating);
    }

    public static void unpublish(Chunk chunk) {
        if (!(chunk instanceof GeneratedChunk binding)) return;
        var token = binding.chunker$publication();
        if (token == null) return;
        token.set(false);
        binding.chunker$publication(null);
    }

    public static void cancel(GenerationStep<?> step, World world, int x, int z) {
        var window = ACTIVE.get();
        if (window != null && window.valid(world) && ChunkAccess.generatingIn(world))
            window.graph.cancel(step, new ChunkPos(x, z));
    }

    public static <T> Optional<T> take(GenerationStep<T> step, Chunk chunk) {
        var window = ACTIVE.get();
        if (window == null || !(chunk instanceof GeneratedChunk binding)
            || !window.valid(chunk.worldObj)
            || !ChunkAccess.generatingIn(chunk.worldObj)) return Optional.empty();
        var token = binding.chunker$publication();
        if (token == null || !token.get() || !window.installed(chunk)) return Optional.empty();
        return window.graph.take(step, chunk.xPosition, chunk.zPosition, token);
    }

    public static <T> Optional<T> takePublished(GenerationStep<T> step, World world, IChunkProvider generator, int x,
        int z) {
        var window = ACTIVE.get();
        if (window == null || window.generator != generator || !window.valid(world) || !ChunkAccess.generatingIn(world))
            return Optional.empty();
        var chunk = window.loaded(x, z);
        if (!(chunk instanceof GeneratedChunk binding)) return Optional.empty();
        var token = binding.chunker$publication();
        if (token == null || !token.get()) return Optional.empty();
        return window.graph.take(step, x, z, token);
    }

    public static <T> boolean submit(GenerationStep<T> step, World world, int x, int z,
        Function<WorldGenRegion, T> task) {
        var window = ACTIVE.get();
        return window != null && window.valid(world)
            && ChunkAccess.generatingIn(world)
            && window.graph.submit(step, new ChunkPos(x, z), task);
    }

    public static <T> Optional<T> take(GenerationStep<T> step, World world, IChunkProvider generator, int x, int z) {
        var window = ACTIVE.get();
        if (window == null || !window.valid(world)
            || generator != null && generator != window.generator
            || !ChunkAccess.generatingIn(world)) return Optional.empty();
        return window.graph.take(step, x, z);
    }

    private final List<GenerationStep<?>> registered = snapshot();
    private final List<Capture<?>> captures = captures();
    private final Set<GenerationSeries<?, ?>> series = seriesSnapshot();
    private final Map<WorldServer, Window> windows = new IdentityHashMap<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
        THREADS,
        THREADS,
        15L,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(CAPACITY),
        task -> {
            var thread = new Thread(task, "Chunker stage worker");
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });

    public GenerationRuntime() {
        workers.allowCoreThreadTimeOut(true);
    }

    public void begin(WorldServer world, GenerationWindow pending) {
        if (registered.isEmpty() && series.isEmpty()) return;
        if (ACTIVE.get() != null) throw new IllegalStateException("Nested generation scope");
        var generator = world.theChunkProviderServer.currentChunkProvider;
        if (generator == null) return;
        var window = windows.get(world);
        if (window == null || !window.valid(world)) {
            release(world);
            var version = revision;
            var settings = new GenerationWorld(
                world.getSeed(),
                world.provider.dimensionId,
                world.getWorldInfo()
                    .getTerrainType()
                    .getWorldTypeName(),
                generator.getClass()
                    .getName(),
                !world.provider.hasNoSky);
            window = new Window(
                world,
                version,
                new GenerationGraph(settings, registered, workers),
                workers,
                series,
                captures);
            windows.put(world, window);
        }
        window.idle = 0;
        window.graph.schedule(pending);
        ACTIVE.set(window);
    }

    public void end() {
        var window = ACTIVE.get();
        if (window == null || window.workers != workers) return;
        window.retire();
        window.graph.endRestores();
        ACTIVE.remove();
    }

    public void tick() {
        if (windows.isEmpty()) return;
        windows.values()
            .removeIf(window -> {
                if (window.valid(window.world) && ++window.idle < 40) return false;
                window.close();
                return true;
            });
    }

    public void release(WorldServer world) {
        var window = windows.remove(world);
        if (window != null) window.close();
    }

    public void release(int dimension) {
        if (windows.isEmpty()) return;
        for (var world : List.copyOf(windows.keySet())) {
            if (world.provider.dimensionId == dimension) release(world);
        }
    }

    public void clear() {
        for (var window : windows.values()) window.close();
        windows.clear();
    }

    @Override
    public void close() {
        clear();
        workers.shutdownNow();
    }
}
