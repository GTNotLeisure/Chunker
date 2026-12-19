package dev.chunker.network;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

public class Protocol {

    public static final String CHANNEL = "chunker:lod";
    public static final int VERSION = 5;
    public static final int PART_BYTES = 24 * 1024;
    public static final int HEADER_BYTES = 21;
    public static final int MAX_WINDOW = 64;
    public static final int REQUEST_BYTES = 17;

    private Protocol() {}

    public record Request(int session, int dimension, int radius, int window, int acknowledged, boolean includeLoaded) {

        public byte[] encode() {
            return ByteBuffer.allocate(REQUEST_BYTES)
                .put((byte) VERSION)
                .putInt(session)
                .putInt(dimension)
                .putShort((short) radius)
                .put((byte) window)
                .putInt(acknowledged)
                .put((byte) (includeLoaded ? 1 : 0))
                .array();
        }

        public static Request read(byte[] packet) {
            if (packet.length != REQUEST_BYTES) return null;
            var in = ByteBuffer.wrap(packet);
            if (in.get() != VERSION) return null;
            int session = in.getInt(), dimension = in.getInt();
            int radius = in.getShort(), window = in.get() & 255, acknowledged = in.getInt();
            int loaded = in.get() & 255;
            if (radius < 0 || radius > 512 || window > MAX_WINDOW || acknowledged < 0 || loaded > 1) return null;
            return new Request(session, dimension, radius, window, acknowledged, loaded == 1);
        }
    }

    public static byte[] part(int session, int dimension, int sequence, byte[] payload, int offset, int length) {
        return ByteBuffer.allocate(HEADER_BYTES + length)
            .put((byte) VERSION)
            .putInt(session)
            .putInt(dimension)
            .putInt(sequence)
            .putInt(payload.length)
            .putInt(offset)
            .put(payload, offset, length)
            .array();
    }

    public record Packet(int sequence, byte[] payload) {}

    public static class Receiver {

        private final int session;
        private final int dimension;
        private final Consumer<Packet> completed;
        private int sequence = 1;
        private int offset;
        private byte[] current;

        public Receiver(int session, int dimension, Consumer<Packet> completed) {
            this.session = session;
            this.dimension = dimension;
            this.completed = completed;
        }

        public void receive(byte[] part) throws IOException {
            if (part.length <= HEADER_BYTES || part.length > PART_BYTES + HEADER_BYTES)
                throw new IOException("Invalid fragment size");
            var buffer = ByteBuffer.wrap(part);
            if (buffer.get() != VERSION || buffer.getInt() != session || buffer.getInt() != dimension) return;
            int number = buffer.getInt(), length = buffer.getInt(), start = buffer.getInt();
            if (number != sequence || length <= 0
                || length > TerrainCodec.MAX_BYTES
                || start != offset
                || start + buffer.remaining() > length
                || (current != null && length != current.length)) throw new IOException("Unexpected terrain fragment");
            if (current == null) current = new byte[length];
            int bytes = buffer.remaining();
            buffer.get(current, offset, bytes);
            offset += bytes;
            if (offset == length) {
                completed.accept(new Packet(sequence++, current));
                current = null;
                offset = 0;
            }
        }
    }
}
