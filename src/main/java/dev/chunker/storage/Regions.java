package dev.chunker.storage;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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

    public static ChunkPos position(ChunkPos region, int slot) {
        return new ChunkPos(
            Math.addExact(Math.multiplyExact(region.x(), 32), slot & 31),
            Math.addExact(Math.multiplyExact(region.z(), 32), slot >> 5));
    }
}
