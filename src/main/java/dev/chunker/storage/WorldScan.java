package dev.chunker.storage;

import java.io.DataOutput;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

import dev.chunker.area.ChunkPos;
import dev.chunker.area.Selection.Footprint;

public class WorldScan {

    private final Map<ChunkPos, Region> regions = new HashMap<>();
    private final ArrayDeque<Region> frontier = new ArrayDeque<>();
    private final Footprint area;

    private WorldScan(Footprint area) {
        this.area = area;
    }

    public static void write(Path directory, Footprint area, DataOutput output) throws IOException {
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException(directory.toString());
        var scan = new WorldScan(area);
        scan.index(directory);
        for (var region : scan.regions.values()) {
            checkInterrupted();
            region.findBoundary();
        }
        while (!scan.frontier.isEmpty()) scan.frontier.removeFirst()
            .excludeExterior();
        var ordered = scan.regions.values()
            .stream()
            .sorted(Comparator.comparing(region -> region.file))
            .toList();
        for (var region : ordered) {
            checkInterrupted();
            region.write(output);
        }
    }

    private void index(Path directory) throws IOException {
        // Scan one extra ring of surrounding regions so unpopulated chunk clusters spanning the selection border are
        // still detected.
        int minX = ((area.x() - area.rx()) >> 5) - 1, maxX = ((area.x() + area.rx()) >> 5) + 1;
        int minZ = ((area.z() - area.rz()) >> 5) - 1, maxZ = ((area.z() + area.rz()) >> 5) + 1;
        try (var files = Files.newDirectoryStream(directory, "r.*.*.mca")) {
            for (var file : files) {
                checkInterrupted();
                ChunkPos key;
                try {
                    key = ChunkPos.fromRegion(
                        file.getFileName()
                            .toString());
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                if (key.x() < minX || key.x() > maxX
                    || key.z() < minZ
                    || key.z() > maxZ
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                var region = new Region(key, file);
                if (!region.saved.isEmpty()) regions.put(key, region);
            }
        }
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread()
            .isInterrupted()) throw new IOException("World scan interrupted");
    }

    private static int slot(int x, int z) {
        return (z & 31) << 5 | (x & 31);
    }

    private class Region {

        private final ChunkPos key;
        private final Path file;
        private final BitSet saved = new BitSet(Regions.SLOTS);
        private final BitSet visited = new BitSet();
        private final BitSet pending = new BitSet();
        private boolean queued;

        private Region(ChunkPos key, Path file) throws IOException {
            this.key = key;
            this.file = file;
            try (var channel = FileChannel.open(file, StandardOpenOption.READ)) {
                var header = ByteBuffer.allocate(Regions.SECTOR);
                Regions.read(channel, header);
                long sectors = channel.size() / Regions.SECTOR;
                for (int i = 0; i < Regions.SLOTS; i++) {
                    int address = header.getInt(i * Integer.BYTES);
                    if (address == 0) continue;
                    int start = address >>> 8, count = address & 255;
                    if (start < 2 || count == 0 || start + count > sectors)
                        throw new IOException("Invalid chunk location at slot " + i + " in " + file);
                    saved.set(i);
                }
            }
        }

        private Region owner(int x, int z) {
            return ((x | z) & ~31) == 0 ? this : regions.get(key.offset(x >> 5, z >> 5));
        }

        private void findBoundary() {
            boolean full = saved.cardinality() == Regions.SLOTS;
            for (int i = saved.nextSetBit(0); i >= 0; i = saved.nextSetBit(i + 1)) {
                int x = i & 31, z = i >> 5;
                if (full && x > 0 && x < 31 && z > 0 && z < 31) continue;
                if (touchesGap(x, z)) enqueue(i);
            }
        }

        private boolean touchesGap(int x, int z) {
            for (int nx = x - 1; nx <= x + 1; nx++) {
                for (int nz = z - 1; nz <= z + 1; nz++) {
                    var region = owner(nx, nz);
                    if (region == null || !region.saved.get(slot(nx, nz))) return true;
                }
            }
            return false;
        }

        private void enqueue(int i) {
            if (!saved.get(i) || visited.get(i)) return;
            visited.set(i);
            pending.set(i);
            if (!queued) {
                queued = true;
                frontier.addLast(this);
            }
        }

        private void excludeExterior() throws IOException {
            // Inspect NBT only along the unpopulated frontier; once a populated chunk is reached, it blocks the flood
            // fill from entering the interior.
            try (var channel = FileChannel.open(file, StandardOpenOption.READ)) {
                var header = ByteBuffer.allocate(Regions.SECTOR);
                Regions.read(channel, header);
                int i;
                while ((i = pending.nextSetBit(0)) >= 0) {
                    checkInterrupted();
                    pending.clear(i);
                    int address = header.getInt(i * Integer.BYTES);
                    if (address != 0 && ChunkMetadata.populated(channel, address)) continue;
                    saved.clear(i);
                    int x = i & 31, z = i >> 5;
                    for (int nx = x - 1; nx <= x + 1; nx++) {
                        for (int nz = z - 1; nz <= z + 1; nz++) {
                            var region = owner(nx, nz);
                            if (region != null) region.enqueue(slot(nx, nz));
                        }
                    }
                }
            }
            queued = false;
        }

        private void write(DataOutput output) throws IOException {
            for (int i = saved.nextSetBit(0); i >= 0; i = saved.nextSetBit(i + 1)) {
                var pos = Regions.position(key, i);
                if (pos.valid() && area.contains(pos.x(), pos.z())) output.writeLong(pos.key());
            }
        }
    }
}
