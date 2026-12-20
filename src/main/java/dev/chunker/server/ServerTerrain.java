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
    private Generation automatic;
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

    private record Generation(WorldServer world, ChunkPos pos, TerrainStream stream) {}

    private record Viewer(EntityPlayerMP player, TerrainStream stream, int x, int z, int viewDistance) {

        private boolean watches(ChunkPos pos) {
            // Login and teleport can leave watchers around the previous position while the new view loads.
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
        // Invalidate before draining so a live noise switch cannot publish old, unsent previews.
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
            // Switching back to preview must not publish a chunk left half-decorated by a failed generator.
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
        prepareTerrain(source, pos);
    }

    private void prepareTerrain(TerrainPreparation source, ChunkPos pos) {
        if (failedTerrain.contains(source.getClass())) return;
        try {
            // A neighboring target usually leaves just the southeast corner to be generated.
            source.prepareTerrain(pos.x() + 1, pos.z() + 1, workers);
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
        // Optional pure work has lower priority than frames waiting for delivery.
        if (!workers.getQueue()
            .isEmpty()) return;
        var manager = world.getWorldChunkManager();
        if (manager instanceof PopulationPreparation source) preparePopulation(source, chunkX, chunkZ);

        // One corner can trigger several population callbacks. Only the requested target starts lookahead.
        var target = automatic;
        if (target == null || target.world() != world
            || target.pos()
                .x() != chunkX
            || target.pos()
                .z() != chunkZ
            || !(manager instanceof TerrainPreparation source)) return;
        automatic = null;
        if (!workers.getQueue()
            .isEmpty()) return;
        var next = target.stream()
            .scan()
            .peekTarget();
        if (next != null && !next.equals(target.pos())) prepareTerrain(source, next);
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

    /** Only disk hits justify speculating on the next band of a manual traversal. */
    public void manual(int dimension, ChunkPos pos, Consumer<WorldServer> diskHit) {
        var interrupted = access.interruptedAt(dimension);
        if (interrupted != null) throw new IllegalStateException("Previous generation failed near " + interrupted);
        Chunk chunk;
        try {
            var world = ChunkAccess.loadWorld(dimension);
            var existing = access.read(world, pos);
            if (existing != null && existing.isTerrainPopulated) {
                chunk = existing;
                if (!chunk.isChunkLoaded) diskHit.accept(world);
                stored++;
            } else {
                prepareTerrain(world, pos);
                chunk = access.manual(world, pos);
                realChunks++;
            }
        } catch (IOException error) {
            // Do not hand a failed read to the generator as an empty chunk.
            throw new UncheckedIOException(error);
        }
        if (viewers.isEmpty()) return;
        // Previews must give way to a newly populated target even when it was already visited.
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

    /** All world, block and provider access finishes before a frame crosses the worker boundary. */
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
        // A refresh is read-only. Population may also touch an as-yet unpopulated frontier chunk.
        if (refresh && (chunk == null || !chunk.isTerrainPopulated)) {
            if (scan.awaitingInitial(pos)) throw new IOException("Newly populated chunk not readable at " + pos);
            scan.mark(pos);
            return;
        }
        if (settings.mode() == Mode.REAL && (chunk == null || !chunk.isTerrainPopulated)) {
            prepareTerrain(world, pos);
            automatic = new Generation(world, pos, stream);
            try {
                chunk = access.generate(world, pos);
            } finally {
                automatic = null;
            }
            realChunks++;
            // Fold population and the first save into one snapshot. Hold coordinates only, never unloaded chunks.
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
        // This lookup follows access.read, so a saved or loaded chunk always wins.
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
                // A failed sample has no sequence number and must not break an otherwise healthy subscription.
                report(error);
                return null;
            }
        }, workers);
    }

    /** All matching receivers reuse one encoded frame in the order scheduled on the server thread. */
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
