package dev.chunker.worldgen;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntFunction;

import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;

import dev.chunker.api.worldgen.ChunkStatus;
import dev.chunker.area.ChunkPos;

/**
 * One traversal of the physical requests for both the terrain provider and the detached graph.
 * Never call a modded provider or load a chunk to fill a speculative window.
 */
public record GenerationWindow(List<ChunkPos> requested, List<ChunkPos> terrain) {

    private static final int LOOKAHEAD = 6;

    public GenerationWindow {
        requested = List.copyOf(requested);
        terrain = List.copyOf(terrain);
    }

    public static GenerationWindow collect(WorldServer world, ChunkPos center, IntFunction<ChunkPos> following) {
        return collect(world, center, following, ignored -> ChunkStatus.EMPTY);
    }

    public static GenerationWindow collect(WorldServer world, ChunkPos center, IntFunction<ChunkPos> following,
        Function<ChunkPos, ChunkStatus> persisted) {
        var provider = world.theChunkProviderServer;
        boolean indexed = provider.getClass() == ChunkProviderServer.class && world.getClass() == WorldServer.class;
        var requested = new ArrayList<ChunkPos>(LOOKAHEAD * 4);
        var terrain = new ArrayList<ChunkPos>(LOOKAHEAD * 4);
        for (int i = 0; i < LOOKAHEAD; i++) {
            var target = i == 0 ? center : following.apply(i);
            if (target == null) break;
            if (!target.valid()) continue;
            var loaded = indexed ? loaded(world, target) : null;
            var status = status(target, loaded, indexed, persisted);
            var area = status == ChunkStatus.FEATURES ? ChunkNeighborhood.LOAD : ChunkNeighborhood.GENERATE;
            for (int j = 0; j < area.size(); j++) {
                var pos = area.corner(target, j);
                if (!pos.valid() || requested.contains(pos)) continue;
                var stage = j == 0 || !indexed ? status : status(pos, loaded(world, pos), true, persisted);
                if (stage == ChunkStatus.FEATURES) continue;
                requested.add(pos);
                if (stage == ChunkStatus.EMPTY) terrain.add(pos);
            }
        }
        return new GenerationWindow(requested, terrain);
    }

    // A 1.7.10 population flag makes another manual pass unnecessary. It does not prove
    // that light, entities or FULL publication have completed.
    private static ChunkStatus status(ChunkPos pos, Chunk loaded, boolean indexed,
        Function<ChunkPos, ChunkStatus> persisted) {
        if (loaded != null) return loaded.isTerrainPopulated ? ChunkStatus.FEATURES : ChunkStatus.TERRAIN;
        return indexed ? persisted.apply(pos) : ChunkStatus.EMPTY;
    }

    private static Chunk loaded(WorldServer world, ChunkPos pos) {
        var index = world.theChunkProviderServer.loadedChunkHashMap;
        var value = index.getValueByKey(ChunkCoordIntPair.chunkXZ2Int(pos.x(), pos.z()));
        return value instanceof Chunk chunk && chunk.worldObj == world
            && chunk.isChunkLoaded
            && chunk.isAtLocation(pos.x(), pos.z()) ? chunk : null;
    }
}
