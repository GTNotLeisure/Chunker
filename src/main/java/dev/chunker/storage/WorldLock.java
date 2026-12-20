package dev.chunker.storage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public class WorldLock implements AutoCloseable {

    // Lock a single byte far past EOF so backup tools on Windows can still read the empty lock file without contention.
    private static final long LOCK_OFFSET = 1L << 32;

    private final Path world;
    private final FileChannel channel;
    private final FileLock lock;

    public WorldLock(Path world) throws IOException {
        this.world = world;
        var dir = Files.createDirectories(world.resolve("chunker"));
        channel = FileChannel.open(dir.resolve("world.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            lock = channel.tryLock(LOCK_OFFSET, 1, false);
            if (lock == null) throw new IOException("World is in use");
        } catch (IOException | RuntimeException error) {
            channel.close();
            throw error;
        }
    }

    public boolean guards(Path directory) throws IOException {
        return lock.isValid() && Files.isSameFile(world, directory);
    }

    @Override
    public void close() throws IOException {
        try {
            lock.release();
        } finally {
            channel.close();
        }
    }
}
