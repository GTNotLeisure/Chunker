package dev.chunker.storage;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

import dev.chunker.area.ChunkPos;
import dev.chunker.area.Selection;
import dev.chunker.area.Traversal;

public class CoordinateFile implements Traversal {

    private final FileChannel channel;
    private final ByteBuffer page = ByteBuffer.allocate(8192);
    private final long count;
    private long start = -1;

    public CoordinateFile(Path file) throws IOException {
        long length = Files.size(file);
        if (length % Long.BYTES != 0) throw new IOException("Invalid coordinate list " + file);
        this.count = length / Long.BYTES;
        this.channel = FileChannel.open(file, StandardOpenOption.READ);
    }

    public static void prepare(Selection selection, Path data, Path region, Path target) throws IOException {
        var temporary = Files.createTempFile(target.getParent(), "coordinates-", ".tmp");
        try {
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                if ("world".equals(selection.pattern())) {
                    WorldScan.write(region, selection.footprint(), out);
                } else {
                    String name = selection.pattern()
                        .substring(4);
                    Path file = data.resolve(name + ".csv");
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                        throw new IOException("Missing coordinate file: " + name + ".csv");
                    try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                        int row = 0;
                        String line;
                        while ((line = reader.readLine()) != null) {
                            checkInterrupted();
                            row++;
                            if (row == 1 && line.startsWith("\uFEFF")) line = line.substring(1);
                            line = line.strip();
                            if (line.isEmpty() || line.startsWith("#") || line.equalsIgnoreCase("x,z")) continue;
                            var parts = line.split(",", -1);
                            try {
                                if (parts.length != 2) throw new NumberFormatException();
                                var pos = new ChunkPos(
                                    Integer.parseInt(parts[0].strip()),
                                    Integer.parseInt(parts[1].strip()));
                                if (!pos.valid()) throw new NumberFormatException();
                                out.writeLong(pos.key());
                            } catch (NumberFormatException e) {
                                throw new IOException("Invalid chunk at " + name + ".csv line " + row, e);
                            }
                        }
                    }
                }
            }
            if (!"world".equals(selection.pattern()) && Files.size(temporary) == 0)
                throw new IOException("No matching coordinates");
            checkInterrupted();
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread()
            .isInterrupted()) throw new IOException("Coordinate scan interrupted");
    }

    @Override
    public long size() {
        return count;
    }

    @Override
    public ChunkPos at(long index) throws IOException {
        if (index < 0 || index >= count) throw new IndexOutOfBoundsException(Long.toString(index));
        if (start < 0 || index < start || index >= start + page.limit() / Long.BYTES) {
            start = -1;
            channel.position(index * Long.BYTES);
            page.clear();
            page.limit((int) Math.min(page.capacity(), (count - index) * Long.BYTES));
            Regions.read(channel, page);
            page.flip();
            start = index;
        }
        int offset = (int) (index - start) * Long.BYTES;
        return new ChunkPos(page.getInt(offset), page.getInt(offset + Integer.BYTES));
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
