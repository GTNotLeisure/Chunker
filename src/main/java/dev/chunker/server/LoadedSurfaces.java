package dev.chunker.server;

import java.util.LinkedHashMap;
import java.util.Set;
import java.util.function.BooleanSupplier;

import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;

import dev.chunker.Chunker;
import dev.chunker.area.ChunkPos;
import dev.chunker.config.MapPolicy;
import dev.chunker.terrain.MapSurface;
import dev.chunker.terrain.Snapshots;

public class LoadedSurfaces {

    private static final int SETTLE_TICKS = 5;
    private static final int MAX_PENDING = 1024;

    @FunctionalInterface
    public interface Sink {

        boolean publish(WorldServer world, ChunkPos pos, MapSurface surface, long fingerprint);
    }

    private final LinkedHashMap<WorldServer, Scan> scans = new LinkedHashMap<>();
    private long tick;
    private long errors;

    public void tick(Set<WorldServer> worlds, MapPolicy policy, BooleanSupplier allowWork, Sink sink) {
        tick++;
        if (!policy.enabled() || policy.refreshSeconds() <= 0 || worlds.isEmpty()) {
            scans.clear();
            return;
        }
        scans.keySet()
            .removeIf(world -> !worlds.contains(world));
        for (var world : worlds) scans.computeIfAbsent(world, ignored -> new Scan());

        int available = policy.refreshPerTick();
        int idle = 0;
        while (available > 0 && idle < scans.size() && allowWork.getAsBoolean()) {
            var entry = scans.firstEntry();
            var world = entry.getKey();
            var scan = entry.getValue();
            scans.putLast(world, scan);
            try {
                if (!scan.step(world, tick, policy.refreshSeconds() * 20, sink)) {
                    idle++;
                    continue;
                }
            } catch (RuntimeException | LinkageError error) {
                if (++errors == 1 || errors % 100 == 0)
                    Chunker.LOG.warn("Loaded surface scan failed in dimension " + world.provider.dimensionId, error);
            }
            idle = 0;
            available--;
        }
    }

    public void changed(WorldServer world, ChunkPos pos) {
        var scan = scans.get(world);
        if (scan != null && pos.valid()) scan.schedule(pos, tick);
    }

    public void unload(WorldServer world) {
        scans.remove(world);
    }

    public void subscribed(WorldServer world) {
        var scan = scans.get(world);
        if (scan == null) return;
        // Clear cached fingerprints so the next pass republishes all surfaces, while preserving queued edits and the
        // current pass.
        scan.fingerprints.clear();
        scan.started = 0;
    }

    private static class Scan {

        private final LinkedHashMap<ChunkPos, Long> pending = new LinkedHashMap<>();
        private LinkedHashMap<ChunkPos, Long> fingerprints = new LinkedHashMap<>(256, .75f, true);
        private MapSurface scratch;
        private long started;
        private int cursor;
        private int limit;
        private boolean preferChanges = true;

        private void schedule(ChunkPos pos, long tick) {
            // Preserve the earliest scheduled deadline so continuous block edits cannot delay a refresh indefinitely.
            if (pending.size() < MAX_PENDING) pending.putIfAbsent(pos, tick + SETTLE_TICKS);
        }

        private boolean step(WorldServer world, long tick, int interval, Sink sink) {
            var provider = world.theChunkProviderServer;
            int size = provider.loadedChunks.size();
            limit = Math.min(size, limit);
            if (cursor >= limit && (started == 0 || tick - started >= interval)) {
                if (fingerprints.size() > Math.max(256, size * 3)) fingerprints = new LinkedHashMap<>(256, .75f, true);
                // Snapshot only the list length to avoid copying the world's loaded chunk list or holding chunk
                // references.
                started = tick;
                cursor = 0;
                limit = size;
            }
            var next = pending.firstEntry();
            if (next != null && next.getValue() <= tick && (preferChanges || cursor >= limit)) {
                preferChanges = false;
                var pos = next.getKey();
                pending.remove(pos);
                var loaded = provider.loadedChunkHashMap.getValueByKey(ChunkCoordIntPair.chunkXZ2Int(pos.x(), pos.z()));
                if (loaded instanceof Chunk chunk && eligible(world, chunk) && chunk.isAtLocation(pos.x(), pos.z()))
                    sample(world, chunk, pos, tick, sink);
                else fingerprints.remove(pos);
                return true;
            }
            if (cursor >= limit) return false;
            preferChanges = true;
            var chunk = provider.loadedChunks.get(cursor++);
            if (!eligible(world, chunk)) return true;
            var pos = new ChunkPos(chunk.xPosition, chunk.zPosition);
            if (!pos.valid() || pending.containsKey(pos)) return true;
            // Defer newly seen chunks with no watching players so chunks temporarily borrowed by pregeneration can
            // unload first.
            if (!fingerprints.containsKey(pos) && !world.getPlayerManager()
                .func_152621_a(pos.x(), pos.z())) schedule(pos, tick);
            else sample(world, chunk, pos, tick, sink);
            return true;
        }

        private static boolean eligible(WorldServer world, Chunk chunk) {
            return chunk != null && chunk.worldObj == world
                && chunk.isChunkLoaded
                && chunk.isTerrainPopulated
                && !(chunk instanceof EmptyChunk);
        }

        private void sample(WorldServer world, Chunk chunk, ChunkPos pos, long tick, Sink sink) {
            var surface = Snapshots.map(chunk, scratch);
            long fingerprint = surface.fingerprint();
            var previous = fingerprints.get(pos);
            if (previous != null && previous == fingerprint) {
                scratch = surface;
                return;
            }
            // Detach the scratch buffer before publishing, since one subscriber may keep it even if another asks to
            // retry.
            scratch = null;
            if (!sink.publish(world, pos, surface, fingerprint)) {
                fingerprints.remove(pos);
                schedule(pos, tick);
                return;
            }
            fingerprints.put(pos, fingerprint);
            // Cap the fingerprint cache relative to the currently loaded chunks so it stays bounded as players move
            // around.
            if (fingerprints.size() > 2 * world.theChunkProviderServer.loadedChunks.size())
                fingerprints.pollFirstEntry();
        }
    }
}
