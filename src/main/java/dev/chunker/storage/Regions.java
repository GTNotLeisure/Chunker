package dev.chunker.storage;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;

import dev.chunker.area.ChunkPos;

public class Regions {

    public static final int SECTOR = 4096;
    public static final int HEADER = SECTOR * 2;
    public static final int SLOTS = 1024;

    private Regions() {}

    public static List<Path> list(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException(directory.toString());
        try (var files = Files.list(directory)) {
            return files.filter(
                file -> file.getFileName()
                    .toString()
                    .matches("r\\.-?\\d+\\.-?\\d+\\.mca"))
                .filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                .sorted()
                .toList();
        }
    }

    public static Path file(Path directory, int x, int z) {
        return directory.resolve("r." + (x >> 5) + "." + (z >> 5) + ".mca");
    }

    public static ByteBuffer header(Path file) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.READ)) {
            var buffer = ByteBuffer.allocate(HEADER);
            read(channel, buffer);
            buffer.flip();
            return buffer;
        }
    }

    public static void read(FileChannel channel, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) throw new EOFException("Incomplete region or coordinate data");
        }
    }

    /**
     * Returns occupied chunk slot indices sorted by their starting sector offset in the region file.
     * Processing slots in physical order keeps each rewritten chunk at or before its original sector.
     */
    public static int[] physicalOrder(ByteBuffer header) {
        var records = new long[SLOTS];
        int size = 0;
        for (int slot = 0; slot < SLOTS; slot++) {
            int address = header.getInt(slot * Integer.BYTES);
            if (address != 0) records[size++] = (long) (address >>> 8) << Integer.SIZE | slot;
        }
        Arrays.sort(records, 0, size);
        var slots = new int[size];
        for (int i = 0; i < size; i++) slots[i] = (int) records[i];
        return slots;
    }

    public static int sectors(FileChannel source, int address) throws IOException {
        int count = address & 255;
        if (count != 255) return count;
        // Mods like Hodgepodge and Crucible use a sector count of 255 as a sentinel for oversized chunks, storing the
        // real byte length in the chunk header.
        var prefix = ByteBuffer.allocate(Integer.BYTES);
        source.position((long) (address >>> 8) * SECTOR);
        read(source, prefix);
        long length = prefix.getInt(0) + (long) Integer.BYTES;
        if (length < 254L * SECTOR || length > Integer.MAX_VALUE)
            throw new IOException("Invalid extended sector count");
        return (int) (length / SECTOR) + 1;
    }

    public static void copy(FileChannel source, FileChannel output, int address, int count) throws IOException {
        long offset = (long) (address >>> 8) * SECTOR;
        long left = (long) count * SECTOR;
        while (left > 0) {
            long copied = source.transferTo(offset, left, output);
            if (copied <= 0) throw new IOException("Could not copy sectors");
            offset += copied;
            left -= copied;
        }
    }

    public static ChunkPos position(ChunkPos region, int slot) {
        return new ChunkPos(
            Math.addExact(Math.multiplyExact(region.x(), 32), slot & 31),
            Math.addExact(Math.multiplyExact(region.z(), 32), slot >> 5));
    }
}
