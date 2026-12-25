package dev.chunker.server;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;

import dev.chunker.area.ChunkPos;
import dev.chunker.config.MapPolicy;
import dev.chunker.network.MapNetwork;
import dev.chunker.network.MapPacket;
import dev.chunker.network.MapPacket.Kind;
import dev.chunker.server.MapReader.Region;
import dev.chunker.server.MapReader.Tile;
import dev.chunker.storage.Regions;

public class MapStream implements AutoCloseable {

    private static final int MAX_CHANGES = 512;
    private static final int SAVE_DELAY = 20;

    private record Changes(int ready, BitSet slots, int attempt) {}

    private record Batch(int count, Future<List<Tile>> result) {}

    private final WorldServer world;
    private final AnvilChunkLoader loader;
    private final int session;
    private final int dimension;
    private final Path directory;
    private final ChunkPos center;
    private final MapReader reader;
    private final boolean follow;
    private final LinkedHashMap<ChunkPos, Long> recentlyUpdated = new LinkedHashMap<>(256, .75f, true);
    private final LinkedHashMap<ChunkPos, Future<byte[]>> updates = new LinkedHashMap<>();
    private final LinkedHashMap<ChunkPos, Changes> changes = new LinkedHashMap<>();
    private final ArrayDeque<Tile> ready = new ArrayDeque<>();
    private Future<ArrayDeque<ChunkPos>> listing;
    private ArrayDeque<ChunkPos> regions;
    private Future<Region> indexing;
    private final ArrayDeque<Batch> reading = new ArrayDeque<>(2);
    private int pending;
    private Region offered;
    private Region wanted;
    private int lastRequest;
    private int sent;
    private int acknowledged;
    private int attempt;
    private boolean live;
    private boolean idle;
    private boolean rescan;
    private boolean preferLive = true;
    private boolean reserveTile;
    private volatile boolean closed;

    public MapStream(EntityPlayerMP player, MapPacket request, int tick, MapReader reader) {
        world = player.getServerForPlayer();
        loader = (AnvilChunkLoader) world.theChunkProviderServer.currentChunkLoader;
        directory = ChunkAccess.regionDirectory(world);
        dimension = player.dimension;
        session = request.session();
        follow = request.kind() == Kind.FOLLOW;
        this.reader = reader;
        lastRequest = tick;
        center = new ChunkPos((int) Math.floor(player.posX / 512), (int) Math.floor(player.posZ / 512));
    }

    public boolean matches(WorldServer current) {
        return current == world && world.theChunkProviderServer.currentChunkLoader == loader;
    }

    public boolean expired(int tick) {
        return tick - lastRequest > 300;
    }

    public boolean follows(WorldServer current) {
        return follow && matches(current);
    }

    public boolean accepts(ChunkPos pos) {
        return updates.size() < MapPacket.WINDOW || updates.containsKey(pos);
    }

    public boolean needs(ChunkPos pos, long fingerprint) {
        var previous = recentlyUpdated.get(pos);
        return previous == null || previous != fingerprint;
    }

    public void update(ChunkPos pos, long fingerprint, Future<byte[]> packet) {
        recentlyUpdated.put(pos, fingerprint);
        if (recentlyUpdated.size() > 4096) recentlyUpdated.pollFirstEntry();
        updates.put(pos, packet);
    }

    public int session() {
        return session;
    }

    public void receive(MapPacket packet, int tick) {
        if (packet.sequence() < acknowledged || packet.sequence() > sent) return;
        lastRequest = tick;
        acknowledged = packet.sequence();
        if (packet.kind() != Kind.WANT || offered == null
            || !offered.pos()
                .equals(packet.pos()))
            return;
        var slots = packet.slots();
        // Restrict the requested slots to the server's current offer so the client cannot request arbitrary chunks.
        slots.and(offered.slots());
        if (!slots.isEmpty()) wanted = new Region(offered.pos(), slots);
        offered = null;
    }

    public void saved(ChunkPos pos, int tick) {
        queueSave(pos, tick, 0);
    }

    private void queueSave(ChunkPos pos, int tick, int retry) {
        if (!pos.valid() || rescan) return;
        var region = new ChunkPos(pos.x() >> 5, pos.z() >> 5);
        if (changes.size() >= MAX_CHANGES && !changes.containsKey(region)) {
            // If saves outpace a slow client, drop the change backlog and trigger a full disk rescan instead.
            changes.clear();
            rescan = true;
            return;
        }
        changes
            .computeIfAbsent(
                region,
                ignored -> new Changes(tick + (SAVE_DELAY << retry), new BitSet(Regions.SLOTS), retry))
            .slots()
            .set((pos.z() & 31) << 5 | pos.x() & 31);
    }

    public int tick(EntityPlayerMP player, MapPolicy policy, int tick) throws ExecutionException, InterruptedException {
        // Drain completed batches in submission order so the client receives rows sequentially for northwest shading.
        while (!reading.isEmpty() && reading.getFirst()
            .result()
            .isDone()) {
            var batch = reading.removeFirst();
            pending -= batch.count();
            for (var tile : batch.result()
                .get()) {
                if (tile.data() != null) ready.addLast(tile);
                else if (attempt < 3) queueSave(tile.pos(), tick, attempt + 1);
            }
        }
        int before = sent;
        int remaining = policy.bytesPerTick();
        if (policy.refreshSeconds() == 0) {
            updates.clear();
            recentlyUpdated.clear();
        }
        int updateLimit = Math.min(policy.sendPerTick(), MapPacket.WINDOW - (sent - acknowledged));
        int reserved = 0;
        if (!ready.isEmpty() && !updates.isEmpty() && updateLimit > 0) {
            // Alternate reserving bandwidth and window space between live updates and queued tiles so neither starves,
            // even with a one-packet limit.
            reserveTile = !reserveTile;
            if (reserveTile) reserved = MapPacket.HEADER + ready.getFirst()
                .data().length;
            updateLimit = (updateLimit + (reserveTile ? 0 : 1)) / 2;
        }
        while (!updates.isEmpty() && sent - before < updateLimit && sent - acknowledged < MapPacket.WINDOW) {
            var entry = updates.firstEntry();
            var next = entry.getValue();
            if (!next.isDone()) break;
            var data = next.get();
            if (MapPacket.HEADER + data.length > remaining - reserved) break;
            remaining -= MapPacket.HEADER + data.length;
            MapNetwork.send(player, new MapPacket(Kind.UPDATE, session, dimension, ++sent, entry.getKey(), data));
            updates.pollFirstEntry();
        }
        while (!ready.isEmpty() && sent - before < policy.sendPerTick() && sent - acknowledged < MapPacket.WINDOW) {
            var tile = ready.getFirst();
            var pos = tile.pos();
            if (savedAgain(pos)
                || recentlyUpdated.containsKey(pos) && world.theChunkProviderServer.chunkExists(pos.x(), pos.z())) {
                // Skip stale tiles when a newer save is pending or a live surface update already covers the loaded
                // chunk.
                ready.removeFirst();
                continue;
            }
            int size = MapPacket.HEADER + tile.data().length;
            if (size > remaining) break;
            remaining -= size;
            MapNetwork.send(player, new MapPacket(Kind.TILE, session, dimension, ++sent, tile.pos(), tile.data()));
            ready.removeFirst();
        }
        if (wanted != null) schedule(policy);
        // Request the next saved region while the last batches are still in flight. Live changes and IDLE
        // must stay behind queued reads so a stale surface cannot overtake a save.
        if (offered == null && remaining >= MapPacket.HEADER + Regions.SLOTS / 8) {
            if (wanted == null && reading.isEmpty() && ready.isEmpty()) offer(player, tick);
            else if (!live && changes.isEmpty() && regions != null && !rescan) {
                if (indexing == null && !regions.isEmpty()) indexNext();
                if (wanted == null && indexing != null && indexing.isDone()) offer(player, tick);
            }
        }
        return sent - before;
    }

    private boolean savedAgain(ChunkPos pos) {
        if (changes.isEmpty()) return false;
        var change = changes.get(new ChunkPos(pos.x() >> 5, pos.z() >> 5));
        return change != null && change.slots()
            .get((pos.z() & 31) << 5 | pos.x() & 31);
    }

    private void schedule(MapPolicy policy) {
        int available = Math.min(2 * policy.sendPerTick(), MapPacket.WINDOW - (sent - acknowledged)) - ready.size()
            - pending;
        while (wanted != null && reading.size() < 2 && available > 0) {
            int count = submit(Math.min(policy.sendPerTick(), available));
            if (count == 0) return;
            available -= count;
        }
    }

    private int submit(int limit) {
        var batch = new ArrayList<ChunkPos>(limit);
        var slots = wanted.slots();
        int index = slots.nextSetBit(0);
        while (index >= 0 && batch.size() < limit) {
            batch.add(Regions.position(wanted.pos(), index));
            index = slots.nextSetBit(index + 1);
        }
        boolean savedAgain = live;
        var result = reader.submit(() -> reader.read(world, loader, batch, savedAgain, () -> !closed));
        if (result == null) return 0;
        reading.addLast(new Batch(batch.size(), result));
        pending += batch.size();
        if (index < 0) wanted = null;
        else slots.clear(0, index);
        return batch.size();
    }

    private void offer(EntityPlayerMP player, int tick) throws InterruptedException, ExecutionException {
        if (regions == null) {
            if (listing == null) listing = reader.submit(() -> MapReader.list(directory, center));
            if (listing == null || !listing.isDone()) return;
            regions = listing.get();
            listing = null;
        }
        if (changeReady(tick)) {
            var entry = changes.pollFirstEntry();
            offered = new Region(
                entry.getKey(),
                entry.getValue()
                    .slots());
            preferLive = false;
            live = true;
            attempt = entry.getValue()
                .attempt();
        } else if (indexing != null) {
            if (!indexing.isDone()) return;
            offered = indexing.get();
            indexing = null;
            preferLive = true;
            live = false;
            attempt = 0;
        } else if (!regions.isEmpty()) {
            indexNext();
            return;
        } else if (rescan) {
            rescan = false;
            regions = null;
            return;
        } else {
            if (!changes.isEmpty()) return;
            if (!idle) MapNetwork.send(player, new MapPacket(Kind.IDLE, session, dimension, sent));
            idle = true;
            return;
        }
        if (offered.slots()
            .isEmpty()) {
            offered = null;
            return;
        }
        idle = false;
        MapNetwork.send(
            player,
            new MapPacket(
                Kind.OFFER,
                session,
                dimension,
                sent,
                offered.pos(),
                offered.slots()
                    .toByteArray()));
    }

    private void indexNext() {
        var next = regions.getFirst();
        indexing = reader.submit(() -> reader.index(directory, next));
        if (indexing != null) regions.removeFirst();
    }

    private boolean changeReady(int tick) {
        return !changes.isEmpty() && (preferLive || regions.isEmpty() && indexing == null)
            && tick - changes.firstEntry()
                .getValue()
                .ready() >= 0;
    }

    @Override
    public void close() {
        closed = true;
        if (listing != null) listing.cancel(false);
        if (indexing != null) indexing.cancel(false);
        for (var batch : reading) batch.result()
            .cancel(false);
    }
}
