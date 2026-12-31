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
import java.util.concurrent.atomic.LongAdder;
import java.util.function.IntPredicate;

import net.minecraft.block.Block;
import net.minecraft.block.BlockAir;
import net.minecraft.block.BlockFalling;
import net.minecraft.init.Blocks;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.event.world.ChunkEvent;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.registry.GameRegistry;
import dev.chunker.Chunker;
import dev.chunker.api.worldgen.ChunkStatus;
import dev.chunker.area.ChunkPos;
import dev.chunker.integration.BuriedLight;
import dev.chunker.integration.ExtendedBlocks;
import dev.chunker.integration.GenerationLighting;
import dev.chunker.integration.SectionStorage;
import dev.chunker.terrain.GenerationIndex;
import dev.chunker.terrain.InitialSection;
import dev.chunker.terrain.TerrainSections;
import dev.chunker.worldgen.ChunkNeighborhood;
import dev.chunker.worldgen.GenerationRuntime;

public class ChunkAccess {

    // Retain at most two 64-chunk traversal bands of unpopulated neighbors per dimension and generation source.
    private static final int FRONTIER_LIMIT = 128;
    private static final int FRONTIER_IDLE_TICKS = 40;
    private static final ThreadLocal<WorldServer> LOADING = new ThreadLocal<>();
    private static volatile Batch currentBatch;
    private static final LongAdder FEATURE_WRITES = new LongAdder();

    private final Thread owner = Thread.currentThread();
    private final Block contextualBlock = GameRegistry.findBlock("kubatech", "kubablocks");
    private final List<Chunk> borrowed = new ArrayList<>();
    private final Map<Integer, Chunk> anchors = new HashMap<>();
    private final Map<Integer, Frontier> manualEdges = new HashMap<>();
    private final Map<Integer, Frontier> automaticEdges = new HashMap<>();
    private final Map<Integer, ChunkPos> interrupted = new HashMap<>();
    private final AnvilReadAhead reads = new AnvilReadAhead();
    private Batch batch;

    public static boolean generating() {
        var batch = currentBatch;
        return batch != null && batch.owned() || LOADING.get() != null;
    }

    public static boolean generatingIn(World world) {
        if (world == null) return false;
        var batch = currentBatch;
        return world == (batch != null && batch.owned() ? batch.reading : LOADING.get());
    }

    public static Batch populationBatch(World world) {
        var active = currentBatch;
        return active != null && active.owned() && active.reading == world ? active : null;
    }

    public static long featureWrites() {
        return FEATURE_WRITES.sum();
    }

    public boolean generating(WorldServer world) {
        return isOwnerThread() && generatingIn(world);
    }

    public AnvilReadAhead reads() {
        return reads;
    }

    /**
     * Opens a short-lived batch cache so loaded corner chunks can be reused across this tick's
     * ordered generation steps.
     */
    public Batch beginBatch() {
        checkThread();
        if (batch != null) throw new IllegalStateException("Generation batch already open");
        batch = new Batch();
        return batch;
    }

    public class Batch implements AutoCloseable {

        private final Chunk[] recent = new Chunk[64];
        private final Chunk[] loaded = new Chunk[16];
        private final List<WorldServer> lighting = new ArrayList<>(2);
        private WorldServer reading;
        private TerrainSections terrain;
        private Block[] terrainBlocks;
        private byte[] terrainMetadata;
        private int terrainX, terrainZ;
        private int centerX, centerZ, writes;
        private boolean populating;

        private Batch() {}

        private boolean owned() {
            return Thread.currentThread() == owner;
        }

        // One pending constructor per provider. A nested generation can evict the hint, never reuse its buffers.
        public void stageTerrain(int x, int z, Block[] blocks, byte[] metadata, TerrainSections sections) {
            if (!owned() || reading == null) return;
            terrainX = x;
            terrainZ = z;
            terrainBlocks = blocks;
            terrainMetadata = metadata;
            terrain = sections;
        }

        public TerrainSections takeTerrain(int x, int z, Block[] blocks, byte[] metadata) {
            if (!owned() || reading == null
                || x != terrainX
                || z != terrainZ
                || blocks != terrainBlocks
                || metadata != terrainMetadata) return null;
            var result = terrain;
            clearTerrain();
            return result;
        }

        private void clearTerrain() {
            terrain = null;
            terrainBlocks = null;
            terrainMetadata = null;
        }

        // A nested population owns its own write radius until it returns, even on an exception.
        public void populate(int x, int z, Runnable callback) {
            if (!owned() || reading == null) throw new IllegalStateException("Outside generation");
            int previousX = centerX, previousZ = centerZ;
            boolean previous = populating;
            centerX = x;
            centerZ = z;
            populating = true;
            try {
                callback.run();
            } finally {
                centerX = previousX;
                centerZ = previousZ;
                populating = previous;
            }
        }

        public boolean writeBlock(Chunk chunk, ExtendedBlockStorage section, int x, int y, int z, Block block) {
            int radius = ChunkStatus.FEATURES.writeRadius();
            if (!populating || !owned()
                || chunk.worldObj != reading
                || chunk.getClass() != Chunk.class
                || !chunk.isChunkLoaded
                || reading.captureBlockSnapshots
                || reading.restoringBlockSnapshots
                || Math.abs((long) chunk.xPosition - centerX) > radius
                || Math.abs((long) chunk.zPosition - centerZ) > radius
                || ((x | y | z) & ~15) != 0
                || section.getClass() != ExtendedBlockStorage.class
                || !(section instanceof InitialSection storage)
                || !storage.chunker$writeBlock(y << 8 | z << 4 | x, block)) return false;
            writes++;
            return true;
        }

        private int slot(int x, int z) {
            return ((z & 3) << 4) | (x & 15);
        }

        private void remember(Chunk chunk) {
            recent[slot(chunk.xPosition, chunk.zPosition)] = chunk;
        }

        // The native queues already own every position. Keep only world identities here so
        // reads and native save barriers can consume a channel without us replaying it.
        private void trackLighting(WorldServer world) {
            if (BuriedLight.supported() && !lighting.contains(world)) lighting.add(world);
        }

        private void finishLighting(WorldServer world) {
            if (lighting.remove(world)) GenerationLighting.finish(world);
        }

        private int localSlot(int x, int z) {
            return (x & 3) | (z & 3) << 2;
        }

        private void forget(Chunk chunk) {
            int slot = slot(chunk.xPosition, chunk.zPosition);
            if (recent[slot] == chunk) recent[slot] = null;
            loaded[localSlot(chunk.xPosition, chunk.zPosition)] = null;
        }

        // Keep the provider's loaded chunks, never block states. A callback can change the very next voxel,
        // including replacing the entire storage section. Misses must still go through normal world loading.
        private Chunk readable(World world, int x, int y, int z) {
            if (world != reading || (y & ~255) != 0
                || x < -30_000_000
                || x >= 30_000_000
                || z < -30_000_000
                || z >= 30_000_000) return null;
            return loadedChunk(x >> 4, z >> 4);
        }

        public Block block(World world, int x, int y, int z) {
            var block = loadedBlock(world, x, y, z);
            return block == null ? world.getBlock(x, y, z) : block;
        }

        // A miss must be distinguishable from air for callers that need the original load sequence.
        public Block loadedBlock(World world, int x, int y, int z) {
            var chunk = readable(world, x, y, z);
            if (chunk == null) return null;
            var block = ExtendedBlocks.read(chunk, x & 15, y, z & 15);
            // GregTech records the last World.getBlock position for KubaBlock material queries.
            return block == contextualBlock && block != Blocks.air ? null : block;
        }

        // A column is valid only for adjacent reads with no intervening callback.
        public Chunk loadedColumn(int x, int z) {
            return reading != null && owned() ? readable(reading, x, 0, z) : null;
        }

        public int metadata(World world, int x, int y, int z) {
            var chunk = readable(world, x, y, z);
            return chunk == null ? world.getBlockMetadata(x, y, z) : chunk.getBlockMetadata(x & 15, y, z & 15);
        }

        public boolean settled(World world, int x, int y, int z, Block block) {
            var chunk = readable(world, x, y, z);
            return chunk != null && BuriedLight.settled(chunk, x, y, z, block);
        }

        // Stop before a possible match or any block whose lookup must update world context.
        public int firstInColumn(int x, int z, int start, int end, Block first, Block second) {
            if (start < 0 || end > 256
                || start >= end
                || first == null
                || second == null
                || first == Blocks.air
                || second == Blocks.air
                || !SectionStorage.supportsLocalIds()) return start;
            var chunk = loadedColumn(x, z);
            if (chunk == null) return start;
            var sections = chunk.getBlockStorageArray();
            if (sections.length != 16) return start;
            int a = Block.getIdFromBlock(first), b = Block.getIdFromBlock(second);
            if (a < 1 || b < 1 || Block.getBlockById(a) != first || Block.getBlockById(b) != second) return start;
            int context = -1;
            if (contextualBlock != null && contextualBlock != Blocks.air) {
                int id = Block.getIdFromBlock(contextualBlock);
                if (id < 1 || Block.getBlockById(id) != contextualBlock) return start;
                context = id & 255;
            }
            int column = (z & 15) << 4 | x & 15;
            for (int y = start; y < end;) {
                int base = y & ~15;
                int limit = Math.min(end - base, 16);
                var section = sections[y >> 4];
                if (section != null) {
                    if (section.getClass() != ExtendedBlockStorage.class || !(section instanceof InitialSection view))
                        return y;
                    int candidate = view.chunker$firstCandidate(column, y - base, limit, a & 255, b & 255, context);
                    if (candidate < limit) return base + candidate;
                }
                y = base + limit;
            }
            return end;
        }

        // Grass and underground decorators descend through air and leaves before drawing offsets.
        // Leave the lowest section to the original do-while loop, which stops before inspecting Y=0.
        public int grassStart(World world, int x, int y, int z) {
            if (y < 16 || Blocks.air.getClass() != BlockAir.class) return y;
            var chunk = readable(world, x, y, z);
            if (chunk == null) return y;
            var sections = chunk.getBlockStorageArray();
            int layer = y >> 4;
            if (layer >= sections.length) return y;
            while (layer > 0 && sections[layer] == null) {
                y = (layer << 4) - 1;
                layer--;
            }
            return y;
        }

        // A scatter spans at most four chunks. Include support and hanging blocks on both sides
        // of its vertical range. Missing chunks and allocated sections always use the real loop.
        public boolean emptyScatter(World world, int x, int y, int z) {
            return emptyVolume(world, x - 7, y - 4, z - 7, x + 7, y + 4, z + 7);
        }

        // Only absent sections are conclusive. A heightmap may ignore transparent decorations.
        public boolean emptyVolume(World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            if (world != reading || minY < 0
                || maxY > 255
                || minX < -30_000_000
                || maxX >= 30_000_000
                || minZ < -30_000_000
                || maxZ >= 30_000_000
                || minX > maxX
                || minY > maxY
                || minZ > maxZ) return false;
            int low = minY >> 4, high = maxY >> 4;
            for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
                for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                    var chunk = loadedChunk(cx, cz);
                    if (chunk == null) return false;
                    var storage = chunk.getBlockStorageArray();
                    if (high >= storage.length) return false;
                    for (int layer = low; layer <= high; layer++) {
                        if (storage[layer] != null) return false;
                    }
                }
            }
            return true;
        }

        private Chunk loadedChunk(int cx, int cz) {
            int slot = localSlot(cx, cz);
            var chunk = loaded[slot];
            if (chunk != null && chunk.isChunkLoaded && chunk.worldObj == reading && chunk.isAtLocation(cx, cz))
                return chunk;
            return lookupChunk(cx, cz, slot);
        }

        private Chunk lookupChunk(int cx, int cz, int slot) {
            var index = reading.theChunkProviderServer.loadedChunkHashMap;
            var value = index.getValueByKey(ChunkCoordIntPair.chunkXZ2Int(cx, cz));
            if (!(value instanceof Chunk chunk) || chunk.getClass() != Chunk.class
                || !chunk.isChunkLoaded
                || chunk.worldObj != reading
                || !chunk.isAtLocation(cx, cz)) return null;
            loaded[slot] = chunk;
            return chunk;
        }

        @Override
        public void close() {
            if (batch != this) return;
            checkThread();
            batch = null;
            if (writes != 0) FEATURE_WRITES.add(writes);
            Arrays.fill(recent, null);
            Arrays.fill(loaded, null);
            for (var world : lighting) GenerationLighting.finish(world);
            lighting.clear();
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
            // Loading a neighboring corner may have finished populating chunks in the frontier, so release any that are
            // now done.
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
        // Avoid initializing an unloaded dimension while saving is disabled (for example, during a server backup).
        return canGenerate(world == null ? require(0) : world);
    }

    public static boolean canGenerate(WorldServer world) {
        // Some server forks (such as Crucible) only toggle save-off on dimensions loaded at the time, so also check the
        // overworld.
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

    /**
     * Reads a chunk from memory or disk without registering it, creating empty region files,
     * loading entities, or triggering terrain population.
     */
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
        // Verify the southeast neighbor chunks can be read before generating, since a provider may mistake a failed
        // Anvil read for an empty slot.
        try {
            if (provider.currentChunkLoader instanceof AnvilChunkLoader loader) {
                for (int i = 1; i < ChunkNeighborhood.GENERATE.size(); i++) {
                    var corner = ChunkNeighborhood.GENERATE.corner(pos, i);
                    if (recent(world, corner.x(), corner.z()) == null && !provider.chunkExists(corner.x(), corner.z()))
                        reads.read(world, corner, loader, false);
                }
            }
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        boolean previousFalling = BlockFalling.fallInstantly;
        boolean populated = false;
        var index = provider.loadedChunkHashMap instanceof GenerationIndex active ? active : null;
        LOADING.set(world);
        boolean cache = batch != null && index != null
            && world.getClass() == WorldServer.class
            && provider.getClass() == ChunkProviderServer.class;
        try {
            if (batch != null) batch.trackLighting(world);
            if (cache) {
                batch.reading = world;
                // This is only a lookup hint. A concurrent server still has its own LOADING
                // context and can always use native reads if another thread owns the hint.
                currentBatch = batch;
            }
            if (index != null) index.chunker$generating(true);
            var target = load(world, pos.x(), pos.z());
            if (!target.isTerrainPopulated) {
                // In 1.7.10, terrain population requires all four chunks in the 2x2 southeast neighborhood to be
                // loaded.
                for (int i = 1; i < ChunkNeighborhood.GENERATE.size(); i++) {
                    var corner = ChunkNeighborhood.GENERATE.corner(pos, i);
                    load(world, corner.x(), corner.z());
                }
                if (!target.isTerrainPopulated) target.populateChunk(provider, provider, pos.x(), pos.z());
                if (!target.isTerrainPopulated)
                    throw new IllegalStateException("Population did not complete at " + pos);
                target.setChunkModified();
            }
            populated = true;
            return target;
        } catch (RuntimeException | LinkageError error) {
            // Forge marks a chunk as populated before mod callbacks complete, so stop generating in this dimension to
            // avoid keeping a half-populated chunk.
            interrupted.put(dimension, pos);
            Chunker.LOG.error(
                "Generation interrupted near {} in dimension {}. Chunker stopped generation in this dimension. Check the save before restarting.",
                pos,
                dimension,
                error);
            throw error;
        } finally {
            // Restore this shared flag unconditionally, as some 1.7.10 generators only reset it on a normal return.
            BlockFalling.fallInstantly = previousFalling;
            if (cache) {
                if (currentBatch == batch) currentBatch = null;
                batch.clearTerrain();
                batch.reading = null;
            }
            LOADING.remove();
            if (index != null) index.chunker$generating(false);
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
        // Invalidate speculative reads on chunk events because ChunkDataEvent.Save fires before the loader writes the
        // updated chunk.
        if (event.world instanceof WorldServer world) reads.invalidate(world, event.getChunk());
    }

    @SubscribeEvent
    public void onLoad(ChunkEvent.Load event) {
        // Track chunks loaded synchronously during our generation (including by modded populators), while ignoring
        // pre-existing and client chunks.
        if (!isOwnerThread() || !(event.world instanceof WorldServer world)) return;
        var chunk = event.getChunk();
        // Evict any cached entry for this slot in case a mod replaces the chunk while a decorator is running.
        if (batch != null) {
            batch.recent[batch.slot(chunk.xPosition, chunk.zPosition)] = null;
            batch.loaded[batch.localSlot(chunk.xPosition, chunk.zPosition)] = null;
        }
        if (generating(world)) {
            borrowed.add(chunk);
            if (chunk.worldObj == world) GenerationRuntime.publish(chunk);
        }
    }

    @SubscribeEvent
    public void onUnload(ChunkEvent.Unload event) {
        if (!isOwnerThread() || !(event.world instanceof WorldServer world)) return;
        int dimension = world.provider.dimensionId;
        var chunk = event.getChunk();
        // A dormant chunk can be published again as the same Java object.
        GenerationRuntime.unpublish(chunk);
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
                // Keep one anchor chunk loaded in non-spawn dimensions during manual tasks so Forge does not unload the
                // empty dimension between steps.
                if (manual && !DimensionManager.shouldLoadSpawn(dimension)
                    && anchors.putIfAbsent(dimension, chunk) == null) continue;
                // Mod callbacks may load distant chunks; only keep unpopulated chunks in the 2x2 southeast neighborhood
                // in the frontier.
                if (populated && !chunk.isTerrainPopulated
                    && ChunkNeighborhood.GENERATE.contains(pos, chunk.xPosition, chunk.zPosition)) {
                    edges.computeIfAbsent(dimension, ignored -> new Frontier())
                        .keep(chunk);
                    continue;
                }
                // Queue the chunk for unload; Forge defers unloads, so a subsequent load in the same batch can still
                // cancel it.
                release(chunk);
            }
        } finally {
            borrowed.clear();
        }
    }

    /**
     * Retires completed or idle frontier chunks once per tick, including when a client stalls or
     * a terrain scan finishes.
     */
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

    /**
     * Drops tracked state when a dimension is unloading, leaving the final save and chunk unloads
     * to the world's chunk provider.
     */
    public void unload(int dimension) {
        if (batch != null) {
            var world = DimensionManager.getWorld(dimension);
            if (world != null) batch.finishLighting(world);
            Arrays.fill(batch.recent, null);
            Arrays.fill(batch.loaded, null);
        }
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
