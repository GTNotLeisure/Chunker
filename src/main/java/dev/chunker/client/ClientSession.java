package dev.chunker.client;

import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.network.NetworkManager;
import net.minecraft.world.chunk.EmptyChunk;

import dev.chunker.network.Protocol;
import dev.chunker.network.Protocol.Packet;
import dev.chunker.network.Protocol.Request;
import dev.chunker.network.TerrainCodec;
import dev.chunker.terrain.TerrainFrame;

public class ClientSession implements AutoCloseable {

    private static final long DELIVERY_BUDGET = TimeUnit.MILLISECONDS.toNanos(5);
    private final NetworkManager connection;
    private final WorldClient world;
    private final int dimension;
    private final int id;
    private final int capacity;
    private final Protocol.Receiver receiver;
    private final ArrayBlockingQueue<Decoded> ready;
    private final ThreadPoolExecutor decoder;
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private int acknowledged;
    private int delivered;
    private int skipped;
    private int lastAck = -1;
    private int lastWindow = -1;
    private int lastRadius;
    private int ticks;
    private long measuredAt = System.nanoTime();
    private int measuredCount;
    private double rate;

    private record Decoded(int sequence, TerrainFrame frame) {}

    public ClientSession(NetworkManager connection, WorldClient world, int id, int capacity) {
        this.connection = connection;
        this.world = world;
        this.dimension = world.provider.dimensionId;
        this.id = id;
        this.capacity = capacity;
        this.ready = new ArrayBlockingQueue<>(capacity);
        this.decoder = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(capacity), r -> {
            var thread = new Thread(r, "Chunker terrain decoder");
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });
        this.receiver = new Protocol.Receiver(id, dimension, this::decode);
    }

    public boolean matches(NetworkManager manager, WorldClient current) {
        return connection == manager && world == current
            && current != null
            && current.provider.dimensionId == dimension;
    }

    public boolean accepts(NetworkManager manager) {
        return manager == connection && !decoder.isShutdown();
    }

    public synchronized void receive(byte[] part) {
        if (failure.get() != null || decoder.isShutdown()) return;
        try {
            receiver.receive(part);
        } catch (IOException | RuntimeException error) {
            failure.compareAndSet(null, error);
        }
    }

    private void decode(Packet packet) {
        decoder.execute(() -> {
            try {
                var terrain = TerrainCodec.decode(dimension, packet.payload());
                if (!ready.offer(new Decoded(packet.sequence(), terrain)))
                    throw new IOException("Terrain window exceeded");
            } catch (IOException | RuntimeException error) {
                failure.compareAndSet(null, error);
            }
        });
    }

    public Request tick(TerrainSink sink) {
        int radius = Math.max(1, Math.min(512, sink.distance()));
        boolean includeLoaded = connection.isLocalChannel() && sink.includeLoaded();
        long start = System.nanoTime();
        int previousAck = acknowledged;
        boolean busy = false;
        while (System.nanoTime() - start < DELIVERY_BUDGET) {
            var next = ready.peek();
            if (next == null) break;
            var frame = next.frame();
            var pos = frame.pos();
            // The server already clipped this frame to the subscribed view before sending it.
            // A brief camera turn between server ticks must not acknowledge and drop a valid edge chunk that the server
            // still considers seen.
            if (!includeLoaded && !(world.getChunkProvider()
                .provideChunk(pos.x(), pos.z()) instanceof EmptyChunk)) {
                skipped++;
            } else {
                if (!sink.submit(frame)) {
                    busy = true;
                    break;
                }
                delivered++;
            }
            ready.remove();
            acknowledged = next.sequence();
        }
        long interval = start - measuredAt;
        if (interval >= TimeUnit.SECONDS.toNanos(1)) {
            rate = (delivered - measuredCount) * 1_000_000_000d / interval;
            measuredCount = delivered;
            measuredAt = start;
        }
        // Keep a smaller window in flight while the renderer is busy but still making progress.
        int window = !busy ? capacity : acknowledged == previousAck ? 0 : capacity / 2;
        ticks++;
        if (window == lastWindow && lastRadius == radius && ticks % 40 != 0 && lastAck == acknowledged) return null;
        lastAck = acknowledged;
        lastWindow = window;
        lastRadius = radius;
        return new Request(id, dimension, radius, window, acknowledged, includeLoaded);
    }

    public Throwable error() {
        return failure.get();
    }

    public Request unsubscribe() {
        return new Request(id, dimension, 0, 0, acknowledged, false);
    }

    public int delivered() {
        return delivered;
    }

    public int skipped() {
        return skipped;
    }

    public double rate() {
        return rate;
    }

    @Override
    public void close() {
        decoder.shutdownNow();
        ready.clear();
    }
}
