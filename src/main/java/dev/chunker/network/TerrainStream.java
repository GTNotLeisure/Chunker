package dev.chunker.network;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import com.google.common.hash.HashCode;
import com.google.common.hash.Hashing;

import dev.chunker.area.ChunkPos;
import dev.chunker.config.Settings;
import dev.chunker.network.Protocol.Request;
import dev.chunker.terrain.NearbyScan;
import dev.chunker.terrain.TerrainFrame;

public class TerrainStream {

    private static final int RECENT_LIMIT = 8192;

    public static class EncodedFrame {

        private final byte[] payload;
        private final HashCode fingerprint;

        private EncodedFrame(byte[] payload) {
            this.payload = payload;
            fingerprint = Hashing.sha256()
                .hashBytes(payload);
        }

        public static EncodedFrame encode(TerrainFrame frame) throws IOException {
            return new EncodedFrame(TerrainCodec.encode(frame));
        }
    }

    private record Pending(ChunkPos pos, CompletableFuture<EncodedFrame> encoded, boolean refresh) {}

    private final NearbyScan scan = new NearbyScan();
    private final ArrayDeque<Pending> queue = new ArrayDeque<>();
    private final ArrayDeque<ChunkPos> inFlight = new ArrayDeque<>();
    private final LinkedHashMap<ChunkPos, HashCode> recent = new LinkedHashMap<>();
    private int centerX, centerZ, activeRadius;
    private final int session;
    private final int dimension;
    private final boolean includeLoaded;
    private int offset;
    private int sent;
    private int acknowledged;
    private int window;
    private int radius;
    private int lastTick;

    public TerrainStream(Request request, int tick) {
        session = request.session();
        dimension = request.dimension();
        includeLoaded = request.includeLoaded();
        update(request, tick);
    }

    public void update(Request request, int tick) {
        window = request.window();
        radius = request.radius();
        acknowledged = Math.max(acknowledged, Math.min(sent, request.acknowledged()));
        lastTick = tick;
    }

    public int session() {
        return session;
    }

    public int dimension() {
        return dimension;
    }

    public boolean includeLoaded() {
        return includeLoaded;
    }

    public boolean expired(int tick) {
        return tick - lastTick > 600;
    }

    public void center(int x, int z, int maximum) {
        center(x, z, maximum, false);
    }

    public void center(int x, int z, int maximum, boolean real) {
        int nextRadius = Math.min(maximum, radius);
        scan.center(x, z, nextRadius, real);
        if (centerX != x || centerZ != z || activeRadius != nextRadius) {
            // Older clients may acknowledge out-of-range frames without storing them. Forget any in-flight
            // or partially sent chunks outside the new bounds before pruning acknowledgements so they are re-sent if
            // the player returns.
            for (var pos : inFlight) if (!scan.contains(pos)) scan.forget(pos);
            if (offset > 0) {
                var partial = queue.getFirst()
                    .pos();
                if (!scan.contains(partial)) scan.forget(partial);
            }
            recent.clear();
            centerX = x;
            centerZ = z;
            activeRadius = nextRadius;
        }
        while (inFlight.size() > sent - acknowledged) inFlight.removeFirst();
    }

    public NearbyScan scan() {
        return scan;
    }

    public boolean accepts(int max) {
        return sent - acknowledged + queue.size() < Math.min(max, window);
    }

    public void enqueue(ChunkPos pos, CompletableFuture<byte[]> data) {
        enqueueEncoded(pos, data.thenApply(bytes -> bytes == null ? null : new EncodedFrame(bytes.clone())));
    }

    public void enqueueEncoded(ChunkPos pos, CompletableFuture<EncodedFrame> data) {
        boolean refresh = scan.needsRefresh(pos);
        scan.mark(pos);
        queue.addLast(new Pending(pos, data, refresh));
    }

    public void refresh(ChunkPos pos) {
        if (!scan.contains(pos)) return;
        if (scan.seen(pos)) {
            var partial = offset == 0 ? null : queue.peekFirst();
            queue.removeIf(
                packet -> packet != partial && packet.pos()
                    .equals(pos));
        }
        scan.refresh(pos);
    }

    public void reset() {
        // Keep the head entry if it is mid-transmission, since the client expects the remaining fragments.
        while (queue.size() > (offset == 0 ? 0 : 1)) queue.removeLast();
        scan.clear();
        recent.clear();
    }

    public void drain(Settings settings, Consumer<byte[]> send) {
        int budget = settings.bytesPerTick();
        int remaining = settings.sendPerTick();
        while (budget > Protocol.HEADER_BYTES && remaining > 0 && !queue.isEmpty() && sent - acknowledged < window) {
            var packet = queue.getFirst();
            if (offset == 0 && !scan.contains(packet.pos())) {
                scan.forget(packet.pos());
                queue.removeFirst();
                continue;
            }
            if (!packet.encoded()
                .isDone()) return;
            var frame = packet.encoded()
                .join();
            if (frame == null) {
                queue.removeFirst();
                continue;
            }
            if (offset == 0 && packet.refresh() && frame.fingerprint.equals(recent.get(packet.pos()))) {
                queue.removeFirst();
                continue;
            }
            var bytes = frame.payload;
            int length = Math.min(Math.min(Protocol.PART_BYTES, budget - Protocol.HEADER_BYTES), bytes.length - offset);
            send.accept(Protocol.part(session, dimension, sent + 1, bytes, offset, length));
            budget -= length + Protocol.HEADER_BYTES;
            offset += length;
            if (offset == bytes.length) {
                recent.remove(packet.pos());
                recent.put(packet.pos(), frame.fingerprint);
                if (recent.size() > RECENT_LIMIT) recent.pollFirstEntry();
                inFlight.addLast(packet.pos());
                sent++;
                queue.removeFirst();
                offset = 0;
                remaining--;
            }
        }
    }

    public int sent() {
        return sent;
    }

    public int acknowledged() {
        return acknowledged;
    }

    public int pending() {
        return queue.size();
    }
}
