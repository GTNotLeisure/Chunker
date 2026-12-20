package dev.chunker.server;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetworkManager;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import dev.chunker.area.ChunkPos;
import dev.chunker.config.Settings;
import dev.chunker.config.Settings.Mode;
import dev.chunker.network.Protocol;
import dev.chunker.network.TerrainCodec;
import dev.chunker.network.TerrainNetwork;
import dev.chunker.network.TerrainStream;
import dev.chunker.network.TerrainStream.EncodedFrame;
import dev.chunker.terrain.PopulationPreparation;
import dev.chunker.terrain.PreviewSource;
import dev.chunker.terrain.PreviewSources;
import dev.chunker.terrain.Snapshots;
import dev.chunker.terrain.TerrainFrame;
import dev.chunker.terrain.TerrainPreparation;

public class ServerTerrain implements AutoCloseable {

    private static final Logger LOG = LogManager.getLogger("Chunker");
    private static final int REFRESH_DELAY = 20;
    private static final int WORKERS = Math.min(
        3,
        Math.max(
            1,
            Runtime.getRuntime()
                .availableProcessors() / 3));

    private final ChunkAccess access;
    private final TerrainNetwork network;
    private final PreviewSources sources;
    private final Map<NetworkManager, TerrainStream> streams = new IdentityHashMap<>();
    private final Map<WorldServer, PreviewCache> samplers = new IdentityHashMap<>();
    private final Set<Class<?>> failedTerrain = new HashSet<>();
    private final Set<Class<?>> failedPopulation = new HashSet<>();
    private final List<Viewer> viewers = new ArrayList<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
        WORKERS,
        WORKERS,
        0,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(Protocol.MAX_WINDOW),
        r -> {
            var thread = new Thread(() -> {
                try {
                    r.run();
                } finally {
                    TerrainCodec.releaseWorker();
                }
            }, "Chunker terrain worker");
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });
    private final AtomicLong previews = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private Settings settings;
    private int tick;
    private int turn;
    private Generation generation;
    private long realChunks;
    private long stored;

    private static class PreviewCache {

        private static final int LIMIT = 2 * Protocol.MAX_WINDOW;
        private final PreviewSource source;
        private final LinkedHashMap<ChunkPos, CompletableFuture<EncodedFrame>> recent = new LinkedHashMap<>(
            LIMIT,
            .75f,
            true);

        private PreviewCache(PreviewSource source) {
            this.source = source;
        }

        private CompletableFuture<EncodedFrame> reuse(ChunkPos pos,
            Supplier<CompletableFuture<EncodedFrame>> producer) {
            var previous = recent.get(pos);
            if (previous != null
                && (!previous.isDone() || !previous.isCompletedExceptionally() && previous.getNow(null) != null))
                return previous;
            var next = producer.get();
            recent.put(pos, next);
            if (recent.size() > LIMIT) recent.pollFirstEntry();
            return next;
        }
    }

    private record Generation(WorldServer world, ChunkPos pos, Supplier<ChunkPos> following) {}

    private record Viewer(EntityPlayerMP player, TerrainStream stream, int x, int z, int viewDistance) {

        private boolean watches(ChunkPos pos) {
            // Check distance to the player's current chunk because login or teleport can briefly leave watchers at the
            // old position.
            if (Math.abs(pos.x() - x) > viewDistance || Math.abs(pos.z() - z) > viewDistance) return false;
            if (stream.includeLoaded() && player.playerNetServerHandler.netManager.isLocalChannel()
                && !stream.scan()
                    .seen(pos))
                return false;
            return player.getServerForPlayer()
                .getPlayerManager()
                .isPlayerWatchingChunk(player, pos.x(), pos.z());
        }
    }

    public record Statistics(int players, long previews, long generated, long stored, long errors, long sent,
        long acknowledged, int pending) {}

    public ServerTerrain(ChunkAccess access, TerrainNetwork network, PreviewSources sources, Settings settings) {
        this.access = access;
        this.network = network;
        this.sources = sources;
        this.settings = settings;
    }

    public void configure(Settings value) {
        if (value.mode() != settings.mode()) {
            access.releaseAutomatic();
            streams.values()
                .forEach(TerrainStream::reset);
            samplers.clear();
        }
        settings = value;
    }

    public void tick(List<EntityPlayerMP> players) {
        tick++;
        viewers.clear();
        streams.entrySet()
            .removeIf(
                entry -> !entry.getKey()
                    .isChannelOpen() || entry.getValue()
                        .expired(tick));
        // Invalidate stale preview samplers before draining streams so an outdated noise configuration cannot send old
        // previews.
        samplers.entrySet()
            .removeIf(entry -> {
                var world = entry.getKey();
                try {
                    if (entry.getValue().source.valid(world)) return false;
                } catch (RuntimeException | LinkageError error) {
                    report(error);
                }
                for (var stream : streams.values()) {
                    if (stream.dimension() == world.provider.dimensionId) stream.reset();
                }
                return true;
            });
        for (var player : players) {
            if (player.playerNetServerHandler == null) continue;
            var manager = player.playerNetServerHandler.netManager;
            var request = network.poll(manager);
            // Stop streaming for dimensions where generation failed so we never publish a half-decorated chunk.
            if (access.interruptedAt(player.dimension) != null) {
                streams.remove(manager);
                continue;
            }
            var stream = streams.get(manager);
            if (stream != null && stream.dimension() != player.dimension) {
                streams.remove(manager);
                stream = null;
            }
            if (request != null && request.dimension() == player.dimension) {
                if (request.radius() == 0) {
                    streams.remove(manager);
                    continue;
                }
                if (stream == null || request.session() != stream.session()) {
                    stream = new TerrainStream(request, tick);
                    streams.put(manager, stream);
                    LOG.info(
                        "Terrain subscription in dimension {} at radius {} chunks",
                        player.dimension,
                        Math.min(settings.radius(), request.radius()));
                } else stream.update(request, tick);
            }
            if (stream == null || settings.mode() == Mode.OFF) continue;
            int x = (int) Math.floor(player.posX / 16), z = (int) Math.floor(player.posZ / 16);
            stream.center(x, z, settings.radius(), settings.mode() == Mode.REAL);
            try {
                stream.drain(settings, packet -> network.send(player, packet));
                viewers.add(
                    new Viewer(
                        player,
                        stream,
                        x,
                        z,
                        player.mcServer.getConfigurationManager()
                            .getViewDistance()));
            } catch (RuntimeException error) {
                streams.remove(manager);
                report(error);
            }
        }
        access.maintain(this::watchingDimension);
    }

    private void prepareTerrain(WorldServer world, ChunkPos pos) {
        if (!workers.getQueue()
            .isEmpty() || !(world.getWorldChunkManager() instanceof TerrainPreparation source)) return;
        prepareTerrain(world, source, pos);
    }

    private void prepareTerrain(WorldServer world, TerrainPreparation source, ChunkPos pos) {
        if (failedTerrain.contains(source.getClass())) return;
        try {
            // Find the first unloaded corner of the 2x2 neighborhood to prepare, checking only the standard provider's
            // loaded index.
            var provider = world.theChunkProviderServer;
            for (int corner = 3; corner >= 0; corner--) {
                int x = pos.x() + (corner & 1), z = pos.z() + (corner >>> 1);
                if (provider.getClass() == ChunkProviderServer.class && provider.chunkExists(x, z)) continue;
                source.prepareTerrain(x, z, workers);
                return;
            }
        } catch (RuntimeException | LinkageError error) {
            failedTerrain.add(source.getClass());
            LOG.warn(
                "Disabling optional terrain preparation for {}",
                source.getClass()
                    .getName(),
                error);
        }
    }

    public void preparePopulation(WorldServer world, int chunkX, int chunkZ) {
        // Skip optional preparation work while workers are busy encoding frames for delivery.
        if (!workers.getQueue()
            .isEmpty()) return;
        var manager = world.getWorldChunkManager();
        if (manager instanceof PopulationPreparation source) preparePopulation(source, chunkX, chunkZ);

        // Loading one corner can trigger multiple population callbacks; only start lookahead for the active target
        // chunk.
        var target = generation;
        if (target == null || target.world() != world
            || target.pos()
                .x() != chunkX
            || target.pos()
                .z() != chunkZ
            || !(manager instanceof TerrainPreparation source)) return;
        generation = null;
        if (!workers.getQueue()
            .isEmpty()) return;
        var next = target.following()
            .get();
        if (next != null && !next.equals(target.pos())) prepareTerrain(world, source, next);
    }

    private Chunk generate(WorldServer world, ChunkPos pos, boolean manual, Supplier<ChunkPos> following) {
        prepareTerrain(world, pos);
        generation = new Generation(world, pos, following);
        try {
            return manual ? access.manual(world, pos) : access.generate(world, pos);
        } finally {
            generation = null;
        }
    }

    private void preparePopulation(PopulationPreparation source, int chunkX, int chunkZ) {
        if (failedPopulation.contains(source.getClass())) return;
        try {
            source.preparePopulation(chunkX, chunkZ, workers);
        } catch (RuntimeException | LinkageError error) {
            failedPopulation.add(source.getClass());
            LOG.warn(
                "Disabling optional population preparation for {}",
                source.getClass()
                    .getName(),
                error);
        }
    }

    public void prefetch() {
        if (settings.mode() != Mode.REAL) return;
        for (var viewer : viewers) {
            var stream = viewer.stream();
            var world = viewer.player()
                .getServerForPlayer();
            if (!stream.accepts(settings.queueSize()) || !ChunkAccess.canGenerate(world)) continue;
            stream.scan()
                .upcoming(
                    tick + 2,
                    Math.min(16, settings.chunksPerTick()),
                    pos -> {
                        if (!viewer.watches(pos)) access.reads()
                            .requestFrame(world, pos);
                    });
        }
    }

    private boolean watchingDimension(int dimension) {
        for (var viewer : viewers) if (viewer.stream()
            .dimension() == dimension) return true;
        return false;
    }

    private boolean needsFrame(int dimension, ChunkPos pos) {
        for (var viewer : viewers) {
            var stream = viewer.stream();
            if (stream.dimension() == dimension && stream.scan()
                .contains(pos)) return true;
        }
        return false;
    }

    public void prefetchManual(WorldServer world, ChunkPos pos) {
        var reads = access.reads();
        if (needsFrame(world.provider.dimensionId, pos)) reads.request(world, pos);
        else reads.requestPopulation(world, pos);
    }

    public void unload(WorldServer world) {
        samplers.remove(world);
        int dimension = world.provider.dimensionId;
        access.unload(dimension);
        streams.values()
            .removeIf(stream -> stream.dimension() == dimension);
        viewers.removeIf(
            viewer -> viewer.stream()
                .dimension() == dimension);
    }

    public boolean watching() {
        return !viewers.isEmpty();
    }

    public void refresh(int dimension, ChunkPos pos) {
        for (var viewer : viewers) {
            var stream = viewer.stream();
            if (stream.dimension() == dimension) stream.scan()
                .changed(pos, tick + REFRESH_DELAY);
        }
    }

    public void manual(int dimension, ChunkPos pos) {
        manual(dimension, pos, ignored -> {});
    }

    /**
     * Generates or loads a chunk for a manual task, invoking {@code diskHit} only when an already
     * populated chunk was read from disk to justify prefetching the next band.
     */
    public void manual(int dimension, ChunkPos pos, Consumer<WorldServer> diskHit) {
        manual(dimension, pos, diskHit, () -> null);
    }

    public void manual(int dimension, ChunkPos pos, Consumer<WorldServer> diskHit, Supplier<ChunkPos> following) {
        var interrupted = access.interruptedAt(dimension);
        if (interrupted != null) throw new IllegalStateException("Previous generation failed near " + interrupted);
        Chunk chunk;
        // Re-check whether any viewer needs this chunk, as players may have moved or subscribed since prefetching.
        boolean capture = needsFrame(dimension, pos);
        try {
            var world = ChunkAccess.loadWorld(dimension);
            if (!capture && access.reads()
                .takePopulated(world, pos)) {
                diskHit.accept(world);
                stored++;
                return;
            }
            var existing = access.read(world, pos);
            if (existing != null && existing.isTerrainPopulated) {
                chunk = existing;
                if (!chunk.isChunkLoaded) diskHit.accept(world);
                stored++;
            } else {
                chunk = generate(world, pos, true, following);
                realChunks++;
            }
        } catch (IOException error) {
            // Propagate read errors instead of letting the generator overwrite a corrupted chunk as if it were empty.
            throw new UncheckedIOException(error);
        }
        if (!capture) return;
        // Force a refresh for viewers in this dimension so the newly populated chunk replaces any earlier preview.
        for (var viewer : viewers) {
            if (viewer.stream()
                .dimension() == dimension)
                viewer.stream()
                    .refresh(pos);
        }
        if (workers.getQueue()
            .remainingCapacity() == 0) return;
        try {
            distribute(dimension, pos, () -> encode(Snapshots.capture(chunk)));
        } catch (RuntimeException | LinkageError error) {
            report(error);
        }
    }

    public boolean step() {
        if (viewers.isEmpty() || workers.getQueue()
            .remainingCapacity() == 0) return false;
        for (int i = 0; i < viewers.size(); i++) {
            if (turn >= viewers.size()) turn = 0;
            var viewer = viewers.get(turn++);
            var stream = viewer.stream();
            if (!stream.accepts(settings.queueSize())) continue;
            var world = viewer.player()
                .getServerForPlayer();
            if (access.interruptedAt(stream.dimension()) != null
                || settings.mode() == Mode.REAL && !ChunkAccess.canGenerate(world)) continue;
            var scan = stream.scan();
            var pos = scan.next(tick, viewer::watches);
            if (pos == null) continue;
            try {
                prepare(world, stream, pos);
            } catch (IOException error) {
                if (scan.readFailed(pos, tick + REFRESH_DELAY)) report(error);
            } catch (RuntimeException | LinkageError error) {
                scan.mark(pos);
                report(error);
            }
            return true;
        }
        return false;
    }

    /**
     * Prepares a terrain frame for the given chunk, completing all world, block, and chunk provider
     * access on the server thread before handing encoding off to a worker.
     */
    private void prepare(WorldServer world, TerrainStream stream, ChunkPos pos) throws IOException {
        int dimension = stream.dimension();
        var scan = stream.scan();
        boolean refresh = scan.needsRefresh(pos);
        if (refresh) {
            var staged = access.reads()
                .takeFrame(world, pos);
            if (staged != null) {
                stored++;
                distribute(dimension, pos, () -> encode(staged));
                return;
            }
        }
        Chunk chunk = access.read(world, pos);
        // Refreshes are read-only and never trigger generation, though population may have touched an unpopulated
        // frontier chunk.
        if (refresh && (chunk == null || !chunk.isTerrainPopulated)) {
            if (scan.awaitingInitial(pos)) throw new IOException("Newly populated chunk not readable at " + pos);
            scan.mark(pos);
            return;
        }
        if (settings.mode() == Mode.REAL && (chunk == null || !chunk.isTerrainPopulated)) {
            chunk = generate(world, pos, false, scan::peekTarget);
            realChunks++;
            // Defer capturing so population and the initial save are folded into one snapshot, storing only coordinates
            // rather than unloaded chunks.
            if (!refresh && scan.defer(pos, tick + REFRESH_DELAY)) {
                for (var viewer : viewers) {
                    var other = viewer.stream();
                    if (other != stream && other.dimension() == dimension) other.scan()
                        .defer(pos, tick + REFRESH_DELAY);
                }
                return;
            }
        } else if (chunk != null) {
            stored++;
        } else {
            var preview = sample(world, dimension, pos);
            if (preview == null) scan.mark(pos);
            else distribute(dimension, pos, () -> preview);
            return;
        }
        var snapshot = chunk;
        distribute(dimension, pos, () -> encode(Snapshots.capture(snapshot)));
    }

    private CompletableFuture<EncodedFrame> sample(WorldServer world, int dimension, ChunkPos pos) {
        var cache = samplers.computeIfAbsent(world, current -> new PreviewCache(sources.create(current, WORKERS)));
        var source = cache.source;
        // Preview sampling only runs after access.read finds nothing, so saved or loaded chunks always take priority.
        if (source instanceof PreviewSource.Reusable reusable)
            return cache.reuse(pos, () -> submit(() -> reusable.sample(dimension, pos), true));
        if (source instanceof PreviewSource.Detached detached)
            return submit(() -> detached.sample(dimension, pos), true);
        var frame = source.sample(dimension, pos);
        return frame == null ? null : submit(() -> frame, true);
    }

    private CompletableFuture<EncodedFrame> encode(TerrainFrame frame) {
        return submit(() -> frame, false);
    }

    private CompletableFuture<EncodedFrame> submit(Supplier<TerrainFrame> producer, boolean preview) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var frame = producer.get();
                if (frame == null) return null;
                var encoded = EncodedFrame.encode(frame);
                if (preview) previews.incrementAndGet();
                return encoded;
            } catch (IOException | RuntimeException | LinkageError error) {
                // Swallow per-frame errors and return null so one failed sample does not break an active subscription.
                report(error);
                return null;
            }
        }, workers);
    }

    /**
     * Distributes a single shared encoded frame to all matching viewers in the order scheduled on
     * the server thread.
     */
    private void distribute(int dim, ChunkPos pos, Supplier<CompletableFuture<EncodedFrame>> producer) {
        CompletableFuture<EncodedFrame> encoded = null;
        for (var viewer : viewers) {
            var stream = viewer.stream();
            var scan = stream.scan();
            if (stream.dimension() != dim || !stream.accepts(settings.queueSize())
                || !scan.contains(pos)
                || (scan.seen(pos) && !scan.needsRefresh(pos))) continue;
            if (viewer.watches(pos)) {
                scan.mark(pos);
                continue;
            }
            if (encoded == null) encoded = producer.get();
            stream.enqueueEncoded(pos, encoded);
        }
    }

    private void report(Throwable error) {
        long count = errors.incrementAndGet();
        if (count == 1 || count % 100 == 0) LOG.warn("Distant terrain errors: " + count, error);
    }

    public Statistics statistics() {
        long sent = 0, acknowledged = 0;
        int pending = 0;
        for (var stream : streams.values()) {
            sent += stream.sent();
            acknowledged += stream.acknowledged();
            pending += stream.pending();
        }
        return new Statistics(
            viewers.size(),
            previews.get(),
            realChunks,
            stored,
            errors.get(),
            sent,
            acknowledged,
            pending);
    }

    @Override
    public void close() {
        streams.clear();
        viewers.clear();
        network.clear();
        samplers.clear();
        workers.shutdownNow();
        access.releaseAll();
    }
}
