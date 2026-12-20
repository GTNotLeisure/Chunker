package dev.chunker.server;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;

import net.minecraft.block.BlockFalling;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.event.world.ChunkEvent;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import dev.chunker.Chunker;
import dev.chunker.area.ChunkPos;

public class ChunkAccess {

    // Keep at most two 64-wide traversal bands per dimension and generation source.
    private static final int FRONTIER_LIMIT = 128;
    private static final int FRONTIER_IDLE_TICKS = 40;
    private static final ThreadLocal<WorldServer> LOADING = new ThreadLocal<>();

    private final Thread owner = Thread.currentThread();
    private final List<Chunk> borrowed = new ArrayList<>();
    private final Map<Integer, Chunk> anchors = new HashMap<>();
    private final Map<Integer, Frontier> manualEdges = new HashMap<>();
    private final Map<Integer, Frontier> automaticEdges = new HashMap<>();
    private final Map<Integer, ChunkPos> interrupted = new HashMap<>();
    private final AnvilReadAhead reads = new AnvilReadAhead();
    private Batch batch;

    public static boolean generating() {
        return LOADING.get() != null;
    }

    public static boolean generatingIn(World world) {
        return world != null && world == LOADING.get();
    }

    public boolean generating(WorldServer world) {
        return isOwnerThread() && generatingIn(world);
    }

    public AnvilReadAhead reads() {
        return reads;
    }

    /** Share loaded corners only during this tick's ordered generation steps. */
    public Batch beginBatch() {
        checkThread();
        if (batch != null) throw new IllegalStateException("Generation batch already open");
        batch = new Batch();
        return batch;
    }

    public class Batch implements AutoCloseable {

        private final Chunk[] recent = new Chunk[64];

        private Batch() {}

        private int slot(int x, int z) {
            return ((z & 3) << 4) | (x & 15);
        }

        private void remember(Chunk chunk) {
            recent[slot(chunk.xPosition, chunk.zPosition)] = chunk;
        }

        private void forget(Chunk chunk) {
            int slot = slot(chunk.xPosition, chunk.zPosition);
            if (recent[slot] == chunk) recent[slot] = null;
        }

        @Override
        public void close() {
            if (batch != this) return;
            checkThread();
            batch = null;
            Arrays.fill(recent, null);
        }
    }

    private Chunk recent(WorldServer world, int x, int z) {
        if (batch == null || world.theChunkProviderServer.getClass() != ChunkProviderServer.class) return null;
        var chunk = batch.recent[batch.slot(x, z)];
        return chunk != null && chunk.worldObj == world && chunk.isChunkLoaded && chunk.isAtLocation(x, z) ? chunk
            : null;
    }

    private static class Frontier {

        private final LinkedHashSet<Chunk> neighbors = new LinkedHashSet<>();
        private int idle;

        private void keep(Chunk chunk) {
            idle = 0;
            neighbors.add(chunk);
            if (neighbors.size() > FRONTIER_LIMIT) release(neighbors.removeFirst());
        }

        private boolean retire(boolean active) {
            if (!active || ++idle >= FRONTIER_IDLE_TICKS) {
                clear();
                return true;
            }
            // Loading one corner can also finish population in adjacent chunks.
            var iterator = neighbors.iterator();
            while (iterator.hasNext()) {
                var chunk = iterator.next();
                if (!chunk.isTerrainPopulated && chunk.isChunkLoaded) continue;
                iterator.remove();
                release(chunk);
            }
            return neighbors.isEmpty();
        }

        private void clear() {
            while (!neighbors.isEmpty()) release(neighbors.removeFirst());
        }
    }

    public static WorldServer require(int dimension) {
        WorldServer world = DimensionManager.getWorld(dimension);
        if (world == null) throw new IllegalStateException("Dimension is not loaded: " + dimension);
        return world;
    }

    public static WorldServer loadWorld(int dimension) {
        if (DimensionManager.getWorld(dimension) == null && DimensionManager.isDimensionRegistered(dimension)) {
            if (!canGenerate(require(0))) throw new IllegalStateException("Saving is disabled");
            DimensionManager.initDimension(dimension);
        }
        return require(dimension);
    }

    public boolean isOwnerThread() {
        return Thread.currentThread() == owner;
    }

    public boolean observingWorldChanges() {
        return isOwnerThread() && !generating();
    }

    public ChunkPos interruptedAt(int dimension) {
        return interrupted.get(dimension);
    }

    public static boolean canGenerate(int dimension) {
        var world = DimensionManager.getWorld(dimension);
        // Avoid opening a new dimension while backups have disabled saving on the server.
        return canGenerate(world == null ? require(0) : world);
    }

    public static boolean canGenerate(WorldServer world) {
        // Crucible only changes the flag on dimensions that were loaded at the time of save-off.
        return canSave(world) && (world.provider.dimensionId == 0 || canSave(require(0)));
    }

    private static boolean canSave(WorldServer world) {
        return !world.levelSaving && world.theChunkProviderServer.canSave();
    }

    public static Path regionDirectory(WorldServer world) {
        if (world.theChunkProviderServer.currentChunkLoader instanceof AnvilChunkLoader loader)
            return loader.chunkSaveLocation.toPath()
                .resolve("region");
        throw new IllegalStateException("World has no Anvil region directory");
    }

    /** Read storage without registering a chunk, creating an empty region, loading entities or firing population. */
    public Chunk read(WorldServer world, ChunkPos pos) throws IOException {
        checkThread();
        var cached = recent(world, pos.x(), pos.z());
        if (cached != null) return cached;
        var provider = world.theChunkProviderServer;
        if (provider.chunkExists(pos.x(), pos.z())) return provider.provideChunk(pos.x(), pos.z());
        if (!(provider.currentChunkLoader instanceof AnvilChunkLoader loader)) return null;
        return reads.read(world, pos, loader, true);
    }

    public Chunk generate(WorldServer world, ChunkPos pos) {
        checkThread();
        return generate(world, pos, false);
    }

    public Chunk manual(int dimension, ChunkPos pos) {
        checkThread();
        return generate(loadWorld(dimension), pos, true);
    }

    public Chunk manual(WorldServer world, ChunkPos pos) {
        checkThread();
        return generate(world, pos, true);
    }

    private void checkThread() {
        if (!observingWorldChanges()) throw new IllegalStateException("Invalid generation context");
    }

    private Chunk generate(WorldServer world, ChunkPos pos, boolean manual) {
        var provider = world.theChunkProviderServer;
        int dimension = world.provider.dimensionId;
        if (interrupted.containsKey(dimension))
            throw new IllegalStateException("Previous generation failed near " + interrupted.get(dimension));
        if (!canGenerate(world)) throw new IllegalStateException("Saving is disabled");
        // A provider can treat a failed Anvil read as an empty slot. Check the population footprint first.
        try {
            if (provider.currentChunkLoader instanceof AnvilChunkLoader loader) {
                for (int i = 1; i < 4; i++) {
                    int x = pos.x() + (i & 1), z = pos.z() + (i >>> 1);
                    if (recent(world, x, z) == null && !provider.chunkExists(x, z))
                        reads.read(world, new ChunkPos(x, z), loader, false);
                }
            }
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        boolean previousFalling = BlockFalling.fallInstantly;
        boolean populated = false;
        LOADING.set(world);
        try {
            var target = load(world, pos.x(), pos.z());
            if (!target.isTerrainPopulated) {
                // In 1.7.10 population is triggered when all four chunks of the southeast square exist.
                load(world, pos.x() + 1, pos.z());
                load(world, pos.x(), pos.z() + 1);
                load(world, pos.x() + 1, pos.z() + 1);
                if (!target.isTerrainPopulated) target.populateChunk(provider, provider, pos.x(), pos.z());
                if (!target.isTerrainPopulated)
                    throw new IllegalStateException("Population did not complete at " + pos);
                target.setChunkModified();
            }
            populated = true;
            return target;
        } catch (RuntimeException | LinkageError error) {
            // Forge sets TerrainPopulated before mod callbacks finish. A second attempt could accept a partial chunk.
            interrupted.put(dimension, pos);
            Chunker.LOG.error(
                "Generation interrupted near {} in dimension {}. Chunker stopped generation in this dimension. Check the save before restarting.",
                pos,
                dimension,
                error);
            throw error;
        } finally {
            // Some 1.7.10 generators reset this shared flag only on normal return.
            BlockFalling.fallInstantly = previousFalling;
            LOADING.remove();
            releaseBorrowed(manual, populated, pos);
        }
    }

    private Chunk load(WorldServer world, int x, int z) {
        var provider = world.theChunkProviderServer;
        Chunk chunk = recent(world, x, z);
        if (chunk == null) chunk = provider.chunkExists(x, z) ? provider.provideChunk(x, z) : provider.loadChunk(x, z);
        if (chunk == null || chunk instanceof EmptyChunk || !chunk.isAtLocation(x, z))
            throw new IllegalStateException("Chunk provider rejected " + x + ", " + z);
        if (batch != null) batch.remember(chunk);
        return chunk;
    }

    @SubscribeEvent
    public void invalidateRead(ChunkEvent event) {
        // ChunkDataEvent.Save is posted before the loader publishes the new version.
        if (event.world instanceof WorldServer world) reads.invalidate(world, event.getChunk());
    }

    @SubscribeEvent
    public void onLoad(ChunkEvent.Load event) {
        // Include synchronous loads caused by modded population. Never claim pre-existing or client chunks.
        if (!isOwnerThread() || !(event.world instanceof WorldServer world)) return;
        var chunk = event.getChunk();
        // A mod can replace a chunk while a decorator is running.
        if (batch != null) batch.recent[batch.slot(chunk.xPosition, chunk.zPosition)] = null;
        if (generating(world)) borrowed.add(chunk);
    }

    @SubscribeEvent
    public void onUnload(ChunkEvent.Unload event) {
        if (!isOwnerThread() || !(event.world instanceof WorldServer world)) return;
        int dimension = world.provider.dimensionId;
        var chunk = event.getChunk();
        if (batch != null) batch.forget(chunk);
        anchors.remove(dimension, chunk);
        var manual = manualEdges.get(dimension);
        if (manual != null) manual.neighbors.remove(chunk);
        var automatic = automaticEdges.get(dimension);
        if (automatic != null) automatic.neighbors.remove(chunk);
    }

    private void releaseBorrowed(boolean manual, boolean populated, ChunkPos pos) {
        var edges = manual ? manualEdges : automaticEdges;
        try {
            for (var chunk : borrowed) {
                if (!chunk.isChunkLoaded) continue;
                int dimension = chunk.worldObj.provider.dimensionId;
                // Forge unloads an empty non-spawn dimension before the next task step.
                if (manual && !DimensionManager.shouldLoadSpawn(dimension)
                    && anchors.putIfAbsent(dimension, chunk) == null) continue;
                // Mod callbacks can load distant chunks. Retain only the unfinished southeast neighbors.
                int dx = chunk.xPosition - pos.x();
                int dz = chunk.zPosition - pos.z();
                if (populated && !chunk.isTerrainPopulated && dx >= 0 && dx <= 1 && dz >= 0 && dz <= 1) {
                    edges.computeIfAbsent(dimension, ignored -> new Frontier())
                        .keep(chunk);
                    continue;
                }
                // Forge queues unloads. A later explicit load in this batch must still be able to cancel one.
                release(chunk);
            }
        } finally {
            borrowed.clear();
        }
    }

    /** Retire completed neighbors once per tick, including when a receiver stalls or a scan finishes. */
    public void maintain(IntPredicate watching) {
        manualEdges.values()
            .removeIf(edge -> edge.retire(true));
        automaticEdges.entrySet()
            .removeIf(
                entry -> entry.getValue()
                    .retire(watching.test(entry.getKey())));
    }

    public void releaseAutomatic() {
        automaticEdges.values()
            .forEach(Frontier::clear);
        automaticEdges.clear();
    }

    /** The world is already being torn down. Its provider owns the final save and unload. */
    public void unload(int dimension) {
        if (batch != null) Arrays.fill(batch.recent, null);
        reads.unload(dimension);
        anchors.remove(dimension);
        manualEdges.remove(dimension);
        automaticEdges.remove(dimension);
    }

    public void release(int dimension) {
        reads.clear(dimension);
        var edge = manualEdges.remove(dimension);
        if (edge != null) edge.clear();
        var anchor = anchors.remove(dimension);
        if (anchor != null) release(anchor);
    }

    public void releaseAll() {
        if (batch != null) batch.close();
        reads.close();
        releaseAutomatic();
        manualEdges.values()
            .forEach(Frontier::clear);
        manualEdges.clear();
        for (int dimension : List.copyOf(anchors.keySet())) release(dimension);
    }

    private static void release(Chunk chunk) {
        WorldServer world = (WorldServer) chunk.worldObj;
        int x = chunk.xPosition, z = chunk.zPosition;
        if (!chunk.isChunkLoaded || world.getPlayerManager()
            .func_152621_a(x, z)
            || world.getPersistentChunks()
                .containsKey(new ChunkCoordIntPair(x, z)))
            return;
        world.theChunkProviderServer.unloadChunksIfNotNearSpawn(x, z);
    }
}
