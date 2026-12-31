package dev.chunker.storage;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

public class ChunkMetadata {

    public static final long NO_REVISION = Long.MIN_VALUE;
    private static final int MAX_ELEMENTS = 16 * 1024 * 1024;
    private static final int BLOCKS = 1;
    private static final int METADATA = 1 << 1;
    private static final int BLOCK_LIGHT = 1 << 2;
    private static final int SKY_LIGHT = 1 << 3;
    private static final int ADD = 1 << 4;
    private static final int BLOCKS_HIGH = 1 << 5;
    private static final int BLOCKS_TOP = 1 << 6;
    private static final int METADATA_HIGH = 1 << 7;
    private static final int METADATA_TOP = 1 << 8;
    private static final int REQUIRED = BLOCKS | METADATA | BLOCK_LIGHT | SKY_LIGHT;

    private ChunkMetadata() {}

    private static class RecordBuffer extends ByteArrayInputStream {

        private RecordBuffer() {
            super(new byte[256 * 1024]);
        }

        private boolean load(DataInputStream source) throws IOException {
            pos = 0;
            count = buf.length;
            count = source.readNBytes(buf, 0, buf.length);
            return count < buf.length;
        }

        private byte[] snapshot() {
            return count < buf.length ? Arrays.copyOf(buf, count) : null;
        }

        // Most skipped NBT tag names are plain ASCII; if non-ASCII bytes appear, leave the position unchanged so
        // DataInputStream.readUTF() can decode it.
        private boolean skipAscii() {
            if (count - pos < Short.BYTES) return false;
            int length = (buf[pos] & 255) << 8 | buf[pos + 1] & 255;
            int end = pos + Short.BYTES + length;
            if (end > count) return false;
            for (int i = pos + Short.BYTES; i < end; i++) {
                if (buf[i] < 0) return false;
            }
            pos = end;
            return true;
        }
    }

    /**
     * A reusable, size-bounded reader for inspecting a chunk record in memory.
     * Records that exceed the internal buffer fall back to a standard Anvil load.
     */
    public static class Probe extends DataInputStream {

        private final RecordBuffer record;

        public Probe() {
            this(new RecordBuffer());
        }

        private Probe(RecordBuffer record) {
            super(record);
            this.record = record;
        }

        public boolean complete(DataInputStream source, int x, int z, long revision) throws IOException {
            return record.load(source) && ChunkMetadata.complete(this, x, z, revision);
        }

        /** Copy a fully buffered record for native decoding when the metadata alone was insufficient. */
        public byte[] snapshot() {
            return record.snapshot();
        }
    }

    public static long inhabitedTime(FileChannel file, int address) throws IOException {
        return read(file, address, "InhabitedTime", 4);
    }

    public static boolean populated(FileChannel file, int address) throws IOException {
        return read(file, address, "TerrainPopulated", 1) > 0;
    }

    /**
     * Checks whether the stream contains a complete chunk record in the current format.
     * Any incomplete, outdated, or unexpected record returns false so the caller falls back to a normal Anvil load.
     */
    public static boolean complete(DataInputStream input, int x, int z, long revision) throws IOException {
        if (input.readUnsignedByte() != 10) return false;
        input.readUTF();
        boolean found = false;
        int type;
        while ((type = input.readUnsignedByte()) != 0) {
            if ("Level".equals(input.readUTF())) {
                if (found || type != 10 || !level(input, x, z, revision)) return false;
                found = true;
            } else skip(input, type, 1, true);
        }
        // Verify that the stream reaches EOF cleanly, including the compression trailer, rather than trusting a flag at
        // the start alone.
        return found && input.read() == -1;
    }

    private static boolean level(DataInputStream input, int x, int z, long expected) throws IOException {
        boolean hasX = false, hasZ = false, populated = false, height = false, biomes = false, sections = false;
        long revision = NO_REVISION;
        int type;
        while ((type = input.readUnsignedByte()) != 0) {
            String name = input.readUTF();
            switch (name) {
                case "xPos" -> {
                    if (type != 3 || hasX || input.readInt() != x) return false;
                    hasX = true;
                }
                case "zPos" -> {
                    if (type != 3 || hasZ || input.readInt() != z) return false;
                    hasZ = true;
                }
                case "TerrainPopulated" -> {
                    if (type != 1 || populated || input.readUnsignedByte() != 1) return false;
                    populated = true;
                }
                case "POSTEA" -> {
                    if (type != 4 || revision != NO_REVISION || expected == NO_REVISION) return false;
                    revision = input.readLong();
                    if (revision != expected) return false;
                }
                case "HeightMap" -> {
                    if (type != 11 || height || input.readInt() != 256) return false;
                    input.skipNBytes(256 * Integer.BYTES);
                    height = true;
                }
                case "Biomes", "Biomes16v2" -> {
                    int bytes = name.equals("Biomes") ? 256 : 512;
                    if (type != 7 || biomes || input.readInt() != bytes) return false;
                    input.skipNBytes(bytes);
                    biomes = true;
                }
                case "Sections" -> {
                    if (type != 9 || sections || !sections(input)) return false;
                    sections = true;
                }
                default -> skip(input, type, 2, true);
            }
        }
        return hasX && hasZ && populated && height && biomes && sections && revision == expected;
    }

    private static boolean sections(DataInputStream input) throws IOException {
        if (input.readUnsignedByte() != 10) return false;
        int count = input.readInt();
        if (count < 1 || count > 16) return false;
        int seen = 0;
        for (int i = 0; i < count; i++) {
            int y = section(input);
            if (y < 0 || y >= 16 || (seen & 1 << y) != 0) return false;
            seen |= 1 << y;
        }
        return true;
    }

    private static int section(DataInputStream input) throws IOException {
        int y = -1, planes = 0, type;
        while ((type = input.readUnsignedByte()) != 0) {
            String name = input.readUTF();
            if (name.equals("Y")) {
                if (type != 1 || y >= 0) return -1;
                y = input.readUnsignedByte();
                continue;
            }
            if (type != 7) return -1;
            int plane = switch (name) {
                case "Blocks" -> BLOCKS;
                case "Data" -> METADATA;
                case "BlockLight" -> BLOCK_LIGHT;
                case "SkyLight" -> SKY_LIGHT;
                case "Add" -> ADD;
                case "BlocksB2Hi" -> BLOCKS_HIGH;
                case "BlocksB3" -> BLOCKS_TOP;
                case "Data1High" -> METADATA_HIGH;
                case "Data2" -> METADATA_TOP;
                default -> 0;
            };
            if (plane == 0 || (planes & plane) != 0) return -1;
            int bytes = switch (plane) {
                case BLOCKS, BLOCKS_TOP, METADATA_TOP -> 4096;
                default -> 2048;
            };
            if (input.readInt() != bytes) return -1;
            input.skipNBytes(bytes);
            planes |= plane;
        }
        // Reject sections that are missing required planes or contain extended upper-bit planes without their
        // corresponding lower planes.
        if ((planes & REQUIRED) != REQUIRED || (planes & (ADD | BLOCKS_HIGH)) == BLOCKS_HIGH
            || (planes & (BLOCKS_HIGH | BLOCKS_TOP)) == BLOCKS_TOP
            || (planes & (METADATA_HIGH | METADATA_TOP)) == METADATA_TOP) return -1;
        return y;
    }

    private static long read(FileChannel file, int address, String tag, int expectedType) throws IOException {
        if ((address >>> 8) < 2 || (address & 255) == 0) throw new IOException("Invalid chunk location");
        int sectors = Regions.sectors(file, address);
        var prefix = ByteBuffer.allocate(5);
        file.position((long) (address >>> 8) * Regions.SECTOR);
        Regions.read(file, prefix);
        int length = prefix.getInt(0) - 1;
        if (length < 1 || length > MAX_ELEMENTS || length > (long) sectors * Regions.SECTOR - 5)
            throw new IOException("Invalid chunk length");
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
            skip(input, type, depth + 1, false);
        }
        // Return -1 when the requested tag is missing so callers treat it as unpopulated or ineligible for trimming.
        return -1;
    }

    private static int length(DataInputStream input) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > MAX_ELEMENTS) throw new IOException("Invalid NBT length");
        return count;
    }

    private static void skip(DataInputStream input, int type, int depth, boolean validate) throws IOException {
        if (depth > 64) throw new IOException("Excessive NBT depth");
        switch (type) {
            case 1 -> input.skipNBytes(1);
            case 2 -> input.skipNBytes(2);
            case 3, 5 -> input.skipNBytes(4);
            case 4, 6 -> input.skipNBytes(8);
            case 7 -> input.skipNBytes(length(input));
            case 8 -> skipString(input, validate);
            case 9 -> {
                int element = input.readUnsignedByte();
                int count = length(input);
                if (validate && (element > 11 || element == 0 && count != 0))
                    throw new IOException("Invalid list type");
                for (int i = 0; i < count; i++) skip(input, element, depth + 1, validate);
            }
            case 10 -> {
                int child;
                while ((child = input.readUnsignedByte()) != 0) {
                    skipString(input, validate);
                    skip(input, child, depth + 1, validate);
                }
            }
            case 11 -> input.skipNBytes(4L * length(input));
            case 12 -> {
                if (validate) throw new IOException("Long arrays require an extended NBT reader");
                input.skipNBytes(8L * length(input));
            }
            default -> throw new IOException("Unknown NBT type");
        }
    }

    private static void skipString(DataInputStream input, boolean validate) throws IOException {
        // When validating, decode modified UTF-8 strictly so malformed strings are rejected just as the standard 1.7.10
        // NBT reader would.
        if (!validate) input.skipNBytes(input.readUnsignedShort());
        else if (!(input instanceof Probe probe) || !probe.record.skipAscii()) input.readUTF();
    }
}
