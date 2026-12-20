package dev.chunker.network;

import java.util.BitSet;

import dev.chunker.area.ChunkPos;
import dev.chunker.storage.Regions;
import dev.chunker.terrain.MapSurface;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

public record MapPacket(Kind kind, int session, int dimension, int sequence, ChunkPos pos, byte[] data) {

    public static final int WINDOW = 256;
    public static final int HEADER = 22;
    private static final int VERSION = 2;
    private static final int MASK_BYTES = Regions.SLOTS / Byte.SIZE;
    private static final Kind[] KINDS = Kind.values();

    public enum Kind {
        SUBSCRIBE,
        FOLLOW,
        ACK,
        WANT,
        STOP,
        OFFER,
        TILE,
        UPDATE,
        IDLE,
        DENIED
    }

    public MapPacket(Kind kind, int session, int dimension, int sequence) {
        this(kind, session, dimension, sequence, new ChunkPos(0, 0), new byte[0]);
    }

    public BitSet slots() {
        return BitSet.valueOf(data);
    }

    public ByteBuf encode() {
        return Unpooled.buffer(HEADER + data.length)
            .writeByte(VERSION)
            .writeByte(kind.ordinal())
            .writeInt(session)
            .writeInt(dimension)
            .writeInt(sequence)
            .writeInt(pos.x())
            .writeInt(pos.z())
            .writeBytes(data);
    }

    public static MapPacket read(ByteBuf input, boolean fromServer) {
        if (input.readableBytes() < HEADER || input.readByte() != VERSION) return null;
        int type = input.readUnsignedByte();
        if (type >= KINDS.length) return null;
        var kind = KINDS[type];
        boolean response = switch (kind) {
            case OFFER, TILE, UPDATE, IDLE, DENIED -> true;
            default -> false;
        };
        if (response != fromServer) return null;
        int session = input.readInt(), dimension = input.readInt(), sequence = input.readInt();
        var pos = new ChunkPos(input.readInt(), input.readInt());
        if (sequence < 0 || !pos.valid()) return null;
        int size = input.readableBytes();
        boolean valid = switch (kind) {
            case OFFER, WANT -> size <= MASK_BYTES && pos.x() >= (-ChunkPos.LIMIT >> 5)
                && pos.z() >= (-ChunkPos.LIMIT >> 5)
                && pos.x() <= ((ChunkPos.LIMIT - 1) >> 5)
                && pos.z() <= ((ChunkPos.LIMIT - 1) >> 5);
            case TILE, UPDATE -> size > 0 && size <= MapSurface.MAX_BYTES;
            default -> size == 0;
        };
        if (!valid) return null;
        var data = new byte[size];
        input.readBytes(data);
        return new MapPacket(kind, session, dimension, sequence, pos, data);
    }
}
