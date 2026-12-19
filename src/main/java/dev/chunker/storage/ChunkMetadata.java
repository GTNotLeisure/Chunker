package dev.chunker.storage;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

public class ChunkMetadata {

    private static final int MAX_ELEMENTS = 16 * 1024 * 1024;

    private ChunkMetadata() {}

    public static long inhabitedTime(FileChannel file, int address) throws IOException {
        return read(file, address, "InhabitedTime", 4);
    }

    public static boolean populated(FileChannel file, int address) throws IOException {
        return read(file, address, "TerrainPopulated", 1) > 0;
    }

    private static long read(FileChannel file, int address, String tag, int expectedType) throws IOException {
        if ((address >>> 8) < 2 || (address & 255) == 0) throw new IOException("Invalid chunk location");
        var prefix = ByteBuffer.allocate(5);
        file.position((long) (address >>> 8) * Regions.SECTOR);
        Regions.read(file, prefix);
        int length = prefix.getInt(0) - 1;
        if (length < 1 || length > (address & 255) * Regions.SECTOR - 5) throw new IOException("Invalid chunk length");
        byte[] data = new byte[length];
        Regions.read(file, ByteBuffer.wrap(data));
        try (var compressed = new ByteArrayInputStream(data); InputStream raw = switch (prefix.get(4)) {
            case 1 -> new GZIPInputStream(compressed);
            case 2 -> new InflaterInputStream(compressed);
            default -> throw new IOException("Unknown chunk compression");
        }; var input = new DataInputStream(new BufferedInputStream(raw))) {
            if (input.readUnsignedByte() != 10) throw new IOException("Invalid NBT root");
            input.readUTF();
            return compound(input, 0, tag, expectedType);
        }
    }

    private static long compound(DataInputStream input, int depth, String tag, int expectedType) throws IOException {
        int type;
        while ((type = input.readUnsignedByte()) != 0) {
            String name = input.readUTF();
            if (depth == 0 && type == 10 && name.equals("Level")) return compound(input, 1, tag, expectedType);
            if (depth == 1 && type == expectedType && name.equals(tag))
                return type == 1 ? input.readUnsignedByte() : input.readLong();
            skip(input, type, depth + 1);
        }
        // A missing tag cannot establish population or satisfy a trim filter.
        return -1;
    }

    private static int length(DataInputStream input) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > MAX_ELEMENTS) throw new IOException("Invalid NBT length");
        return count;
    }

    private static void skip(DataInputStream input, int type, int depth) throws IOException {
        if (depth > 64) throw new IOException("Excessive NBT depth");
        switch (type) {
            case 1 -> input.skipNBytes(1);
            case 2 -> input.skipNBytes(2);
            case 3, 5 -> input.skipNBytes(4);
            case 4, 6 -> input.skipNBytes(8);
            case 7 -> input.skipNBytes(length(input));
            case 8 -> input.skipNBytes(input.readUnsignedShort());
            case 9 -> {
                int element = input.readUnsignedByte();
                int count = length(input);
                for (int i = 0; i < count; i++) skip(input, element, depth + 1);
            }
            case 10 -> {
                int child;
                while ((child = input.readUnsignedByte()) != 0) {
                    input.skipNBytes(input.readUnsignedShort());
                    skip(input, child, depth + 1);
                }
            }
            case 11 -> input.skipNBytes(4L * length(input));
            case 12 -> input.skipNBytes(8L * length(input));
            default -> throw new IOException("Unknown NBT type");
        }
    }
}
