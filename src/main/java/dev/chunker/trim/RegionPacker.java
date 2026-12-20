package dev.chunker.trim;

import static dev.chunker.storage.Regions.HEADER;
import static dev.chunker.storage.Regions.SECTOR;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import dev.chunker.storage.Regions;

public class RegionPacker implements AutoCloseable {

    private static final int PREFIX = Integer.BYTES + 1;
    private static final int ZLIB = 2;
    private final ByteBuffer input = ByteBuffer.allocate(255 * SECTOR);
    private final ByteBuffer packed = ByteBuffer.allocate(255 * SECTOR);
    private final byte[] raw = new byte[2 * 1024 * 1024];
    private final byte[] check = new byte[16384];
    private final Inflater reader = new Inflater();
    private final Deflater writer = new Deflater(Deflater.BEST_COMPRESSION);

    /**
     * Measures the packed size of a region file by running the same compression and validation steps without writing an
     * output file.
     */
    public long measure(Path source) throws IOException {
        return transfer(source, null);
    }

    public long write(Path source, Path destination) throws IOException {
        try (var output = FileChannel.open(destination, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            long length = transfer(source, output);
            output.force(true);
            if (output.size() != length) throw new IOException("Incomplete packed region " + destination);
            return length;
        }
    }

    private long transfer(Path source, FileChannel output) throws IOException {
        var header = Regions.header(source);
        int next = 2;
        try (var channel = FileChannel.open(source, StandardOpenOption.READ)) {
            if (output != null) output.position(HEADER);
            for (int slot : Regions.physicalOrder(header)) {
                int address = header.getInt(slot * Integer.BYTES);
                if ((address & 255) == 255) {
                    int count = Regions.sectors(channel, address);
                    if (output != null) Regions.copy(channel, output, address, count);
                    header.putInt(slot * Integer.BYTES, next << 8 | 255);
                    next += count;
                    continue;
                }
                channel.position((long) (address >>> 8) * SECTOR);
                input.clear()
                    .limit((address & 255) * SECTOR);
                Regions.read(channel, input);
                input.flip();
                ByteBuffer record;
                try {
                    record = compress();
                } catch (DataFormatException | IOException error) {
                    throw new IOException("Invalid chunk in " + source + " at slot " + slot, error);
                }
                int count = record.remaining() / SECTOR;
                header.putInt(slot * Integer.BYTES, next << 8 | count);
                if (output != null) write(output, record);
                next += count;
            }
        }
        if (output != null) {
            output.position(0);
            write(output, header);
        }
        return (long) next * SECTOR;
    }

    private static void write(FileChannel output, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) output.write(buffer);
    }

    private ByteBuffer compress() throws IOException, DataFormatException {
        int length = input.getInt(0);
        if (length < 2 || length > input.limit() - Integer.BYTES) throw new IOException("Invalid Anvil length");
        int bytes = Integer.BYTES + length;
        int limit = (bytes - 1) / SECTOR * SECTOR;
        input.limit(limit + SECTOR);
        // Skip recompression unless it has a realistic chance of crossing a 4 KiB sector boundary and actually saving
        // disk space.
        if (limit == 0 || input.get(Integer.BYTES) != ZLIB || bytes - limit > bytes / 8) return input;
        reader.reset();
        reader.setInput(input.array(), PREFIX, bytes - PREFIX);
        int size = reader.inflate(raw);
        if (!reader.finished()) {
            if (size == raw.length) return input;
            throw new IOException("Incomplete compressed chunk");
        }
        if (reader.getRemaining() != 0) return input;

        // Most standard Anvil chunks can save at most one sector, so try a faster compression level first and escalate
        // only if needed.
        int level = initialLevel(bytes, bytes - limit);
        int compressed = deflate(size, limit, level);
        if (compressed == 0 && level != Deflater.BEST_COMPRESSION)
            compressed = deflate(size, limit, Deflater.BEST_COMPRESSION);
        if (compressed == 0) return input;
        verify(size, compressed);

        int end = PREFIX + compressed;
        int padded = (end + SECTOR - 1) / SECTOR * SECTOR;
        packed.clear()
            .limit(padded);
        packed.putInt(0, compressed + 1);
        packed.put(Integer.BYTES, (byte) ZLIB);
        Arrays.fill(packed.array(), end, padded, (byte) 0);
        return packed;
    }

    private int initialLevel(int bytes, int gap) {
        // Use maximum compression for large or non-standard chunks that might save multiple sectors.
        if (bytes <= 4 * SECTOR && (input.get(PREFIX + 1) & 0xC0) == 0x80) {
            if (gap <= bytes / 100) return 7;
            if (gap <= bytes / 25) return 8;
        }
        return Deflater.BEST_COMPRESSION;
    }

    private int deflate(int size, int limit, int level) {
        writer.reset();
        writer.setLevel(level);
        writer.setInput(raw, 0, size);
        writer.finish();
        int capacity = limit - PREFIX;
        int length = writer.deflate(packed.array(), PREFIX, capacity);
        // Changing the deflater level can cause the first deflate call to return early before all input is consumed.
        if (!writer.finished() && length < capacity)
            length += writer.deflate(packed.array(), PREFIX + length, capacity - length);
        return writer.finished() ? length : 0;
    }

    private void verify(int size, int compressed) throws DataFormatException, IOException {
        reader.reset();
        reader.setInput(packed.array(), PREFIX, compressed);
        int offset = 0;
        while (!reader.finished()) {
            int count = reader.inflate(check);
            if (count == 0 && !reader.finished() || offset + count > size
                || !Arrays.equals(raw, offset, offset + count, check, 0, count))
                throw new IOException("Packed chunk does not match the original NBT");
            offset += count;
        }
        if (offset != size || reader.getRemaining() != 0) throw new IOException("Packed length mismatch");
    }

    @Override
    public void close() {
        writer.end();
        reader.end();
    }
}
