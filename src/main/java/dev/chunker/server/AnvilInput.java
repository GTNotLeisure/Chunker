package dev.chunker.server;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;

import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.RegionFileCache;

import dev.chunker.area.ChunkPos;
import dev.chunker.storage.ChunkMetadata;
import dev.chunker.storage.Regions;

/**
 * A bounded, detached disk input. Only the server may resolve queued writes or turn
 * the bytes into a chunk. The worker never receives a world, loader or live NBT tree.
 */
public class AnvilInput {

    private static final int MAX_BYTES = 256 * 1024;
    private static final AnvilInput POPULATED = new AnvilInput(null);
    private static final AnvilInput VACANT = new AnvilInput(null);
    private static final ThreadLocal<Lookup> LOOKUP = new ThreadLocal<>();

    private final byte[] bytes;

    private AnvilInput(byte[] bytes) {
        this.bytes = bytes;
    }

    private record Lookup(AnvilChunkLoader loader, World world, ChunkPos pos, AnvilInput input) {

        private boolean matches(AnvilChunkLoader source, World current, int x, int z) {
            return loader == source && world == current && pos.x() == x && pos.z() == z;
        }
    }

    // The hook runs only if the loader fell through both pending and in-flight writes.
    // Remove the scope before any subsequent decoder or callback can perform a nested lookup.
    public static boolean stopAtDisk(AnvilChunkLoader loader, World world, int x, int z) {
        var lookup = LOOKUP.get();
        if (lookup == null || lookup.input() != null || !lookup.matches(loader, world, x, z)) return false;
        LOOKUP.remove();
        return true;
    }

    public static DataInputStream stream(AnvilChunkLoader loader, World world, int x, int z) {
        var lookup = LOOKUP.get();
        if (lookup == null || lookup.input() == null || !lookup.matches(loader, world, x, z)) return null;
        LOOKUP.remove();
        return new DataInputStream(new ByteArrayInputStream(lookup.input().bytes));
    }

    private enum Source {
        DISK,
        QUEUED,
        UNKNOWN
    }

    public static boolean unwritten(WorldServer world, AnvilChunkLoader loader, ChunkPos pos) {
        return source(world, loader, pos) != Source.DISK;
    }

    private static Source source(WorldServer world, AnvilChunkLoader loader, ChunkPos pos) {
        if (loader.getClass() != AnvilChunkLoader.class || LOOKUP.get() != null) return Source.UNKNOWN;
        LOOKUP.set(new Lookup(loader, world, pos, null));
        try {
            // An early return or a missing hook makes the result unsuitable for speculative reads.
            if (loader.chunkExists(world, pos.x(), pos.z())) return Source.QUEUED;
            return LOOKUP.get() == null ? Source.DISK : Source.UNKNOWN;
        } finally {
            LOOKUP.remove();
        }
    }

    public boolean populated() {
        return this == POPULATED;
    }

    public boolean vacant() {
        return this == VACANT;
    }

    public static AnvilInput read(File directory, ChunkPos pos, ChunkMetadata.Probe probe, long revision)
        throws IOException {
        if (!exists(directory, pos)) return null;
        try (var input = RegionFileCache.getChunkInputStream(directory, pos.x(), pos.z())) {
            if (input == null) return saved(directory, pos) ? null : VACANT;
            if (probe != null) {
                if (probe.complete(input, pos.x(), pos.z(), revision)) return POPULATED;
                var record = probe.snapshot();
                return record == null ? null : new AnvilInput(record);
            }
            var data = input.readNBytes(MAX_BYTES + 1);
            return data.length <= MAX_BYTES ? new AnvilInput(data) : null;
        }
    }

    private static boolean saved(File directory, ChunkPos pos) {
        var region = RegionFileCache.createOrLoadRegionFile(directory, pos.x(), pos.z());
        synchronized (region) {
            return region.isChunkSaved(pos.x() & 31, pos.z() & 31);
        }
    }

    private static boolean exists(File directory, ChunkPos pos) throws IOException {
        var path = Regions.file(
            directory.toPath()
                .resolve("region"),
            pos.x(),
            pos.z());
        // Opening a missing region through Forge creates it, even for read-only scans.
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class);
        } catch (NoSuchFileException missing) {
            return false;
        }
        if (!attributes.isRegularFile()) throw new IOException("Expected an Anvil region file at " + path);
        long length = attributes.size();
        if (length < Regions.HEADER || length % Regions.SECTOR != 0) {
            // Confirm transient sizes while the writer is extending a region.
            try (var channel = Files.newByteChannel(path)) {
                length = channel.size();
            }
            if (length < Regions.HEADER || length % Regions.SECTOR != 0)
                throw new IOException("Incomplete Anvil region " + path);
        }
        return true;
    }

    public static Chunk load(WorldServer world, ChunkPos pos, AnvilChunkLoader loader, AnvilInput ready)
        throws IOException {
        var directory = loader.chunkSaveLocation;
        var source = source(world, loader, pos);
        boolean queued = source == Source.QUEUED;
        if (source != Source.DISK) ready = null;
        if (ready == null || ready == POPULATED) {
            if (!queued && !exists(directory, pos)) return null;
        } else if (ready == VACANT) {
            // A vacant slot was observed in an existing region. Consult its live index again after
            // resolving the save queue. Never infer absence from a failed or incomplete read.
            if (!saved(directory, pos)) return null;
        }
        boolean replay = ready != null && ready.bytes != null;
        if (replay) LOOKUP.set(new Lookup(loader, world, pos, ready));
        Object[] data;
        try {
            data = loader.loadChunk__Async(world, pos.x(), pos.z());
        } finally {
            if (replay) LOOKUP.remove();
        }
        if (data == null) {
            if (queued || replay || saved(directory, pos)) throw new IOException("Unreadable Anvil chunk at " + pos);
            return null;
        }
        if (!(data[0] instanceof Chunk chunk) || !chunk.isAtLocation(pos.x(), pos.z()))
            throw new IOException("Misplaced Anvil chunk at " + pos);
        return chunk;
    }
}
