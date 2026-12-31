package dev.chunker.server;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetworkManager;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;

import dev.chunker.Chunker;
import dev.chunker.area.ChunkPos;
import dev.chunker.config.MapPolicy;
import dev.chunker.network.MapNetwork;
import dev.chunker.network.MapPacket;
import dev.chunker.network.MapPacket.Kind;
import dev.chunker.terrain.MapSurface;

public class ServerMaps implements AutoCloseable {

    private final MapReader reader = new MapReader();
    private final LoadedSurfaces loaded = new LoadedSurfaces();
    private final Set<WorldServer> watching = new HashSet<>();
    private final Map<NetworkManager, MapStream> streams = new IdentityHashMap<>();
    private int tick;
    private int turn;
    private long sent;

    public int players() {
        return streams.size();
    }

    public long sent() {
        return sent;
    }

    public void configure(List<EntityPlayerMP> players, MapPolicy policy, Predicate<EntityPlayerMP> operator) {
        if (policy.enabled() && !policy.operatorsOnly()) return;
        for (var player : players) {
            if (player.playerNetServerHandler == null || policy.enabled() && operator.test(player)) continue;
            var connection = player.playerNetServerHandler.netManager;
            var stream = streams.get(connection);
            if (stream == null) continue;
            stop(connection);
            if (connection.isChannelOpen()) deny(player, stream.session());
        }
    }

    public void tick(List<EntityPlayerMP> players, MapPolicy policy, Predicate<EntityPlayerMP> operator,
        BooleanSupplier allowWork) {
        tick++;
        watching.clear();
        streams.entrySet()
            .removeIf(entry -> {
                var stream = entry.getValue();
                if (entry.getKey()
                    .isChannelOpen() && !stream.expired(tick)) return false;
                stream.close();
                return true;
            });
        try {
            reader.advance(allowWork);
        } catch (InterruptedException interrupted) {
            Thread.currentThread()
                .interrupt();
            return;
        }
        if (turn >= players.size()) turn = 0;
        for (int index = 0; index < players.size(); index++) {
            var player = players.get((turn + index) % players.size());
            if (player.playerNetServerHandler == null) continue;
            var connection = player.playerNetServerHandler.netManager;
            if (!connection.isChannelOpen()) continue;
            var stream = streams.get(connection);
            var request = MapNetwork.poll(connection);
            if (request == null && stream == null) continue;
            try {
                var world = player.getServerForPlayer();
                boolean allowed = policy.enabled() && (!policy.operatorsOnly() || operator.test(player))
                    && world.theChunkProviderServer.currentChunkLoader instanceof AnvilChunkLoader loader
                    && loader.getClass() == AnvilChunkLoader.class;
                if (stream != null && (!stream.matches(world) || !allowed)) {
                    stop(connection);
                    if (!allowed) deny(player, stream.session());
                    stream = null;
                }
                if (request != null && request.dimension() == player.dimension) {
                    boolean subscribe = request.kind() == Kind.SUBSCRIBE || request.kind() == Kind.FOLLOW;
                    if (subscribe && allowed && (stream == null || stream.session() != request.session())) {
                        stop(connection);
                        stream = new MapStream(player, request, tick, reader);
                        streams.put(connection, stream);
                        if (stream.follows(world)) loaded.subscribed(world);
                    }
                    if (stream == null || stream.session() != request.session()) {
                        if (request.kind() != Kind.STOP) deny(player, request.session());
                    } else if (request.kind() == Kind.STOP) {
                        stop(connection);
                        continue;
                    } else stream.receive(request, tick);
                }
                if (stream != null && stream.follows(world)) watching.add(world);
                if (stream != null && allowWork.getAsBoolean()) sent += stream.tick(player, policy, tick);
            } catch (InterruptedException interrupted) {
                Thread.currentThread()
                    .interrupt();
                return;
            } catch (ExecutionException | RuntimeException | LinkageError error) {
                stop(connection);
                Chunker.LOG.warn("Stopping map synchronization", error);
                if (stream != null) deny(player, stream.session());
            }
        }
        turn++;
        reader.subscribers(streams.size());
        loaded.tick(watching, policy, allowWork, this::publish);
    }

    public void changed(WorldServer world, ChunkPos pos) {
        if (watching.contains(world)) loaded.changed(world, pos);
    }

    private boolean publish(WorldServer world, ChunkPos pos, MapSurface surface, long fingerprint) {
        Future<byte[]> encoded = null;
        boolean delivered = true;
        for (var stream : streams.values()) {
            if (!stream.follows(world) || !stream.needs(pos, fingerprint)) continue;
            if (!stream.accepts(pos)) {
                delivered = false;
                continue;
            }
            if (encoded == null) encoded = reader.compress(surface);
            if (encoded == null) return false;
            stream.update(pos, fingerprint, encoded);
        }
        return delivered;
    }

    private static void deny(EntityPlayerMP player, int session) {
        MapNetwork.send(player, new MapPacket(Kind.DENIED, session, player.dimension, 0));
    }

    private void stop(NetworkManager connection) {
        var stream = streams.remove(connection);
        if (stream != null) stream.close();
    }

    public void saved(WorldServer world, Chunk chunk) {
        if (streams.isEmpty()) return;
        var pos = new ChunkPos(chunk.xPosition, chunk.zPosition);
        reader.invalidate(world, pos);
        if (!chunk.isTerrainPopulated) return;
        for (var stream : streams.values()) {
            if (stream.matches(world)) stream.saved(pos, tick);
        }
    }

    public void queued(WorldServer world, Chunk chunk) {
        for (var stream : streams.values()) {
            if (stream.matches(world)) {
                reader.queued(world, chunk);
                return;
            }
        }
    }

    public void unload(WorldServer world) {
        loaded.unload(world);
        watching.remove(world);
        streams.values()
            .removeIf(stream -> {
                if (!stream.matches(world)) return false;
                stream.close();
                return true;
            });
        reader.barrier(world);
    }

    @Override
    public void close() {
        streams.values()
            .forEach(MapStream::close);
        streams.clear();
        reader.close();
        MapNetwork.clear();
    }
}
