package dev.chunker.client.map;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.zip.CRC32;

import dev.chunker.Chunker;
import dev.chunker.area.ChunkPos;
import dev.chunker.storage.Regions;
import dev.chunker.terrain.TerrainFrame;

public class MapOwnership {

    private static final int LIMIT = 16;
    private static final int ENTRY_BYTES = Short.BYTES + Long.BYTES;
    private static final int COMPACT_BYTES = 32768;
    private final Path directory;
    private final int[] pixels = new int[TerrainFrame.COLUMNS];
    private final LinkedHashMap<ChunkPos, Region> regions = new LinkedHashMap<>(LIMIT, .75f, true);
    private Region lastRegion;
    private long lastKey;
    private boolean warned;

    public MapOwnership(Path directory) {
        this.directory = directory;
    }

    // Returns true only if the tile still matches our last imported hash, so any native map redraw immediately
    // takes ownership.
    public boolean mayRefresh(ChunkPos pos, boolean night, BufferedImage image, int x, int z) {
        return mayRefresh(pos, night, hash(image, x, z));
    }

    public boolean mayRefresh(ChunkPos pos, boolean night, long hash) {
        return hash != 0 && region(pos).hashes[slot(pos, night)] == hash;
    }

    public void remember(ChunkPos pos, boolean night, BufferedImage tile) {
        remember(pos, night, hash(tile, 0, 0));
    }

    public void remember(ChunkPos pos, boolean night, long hash) {
        var region = region(pos);
        int index = slot(pos, night);
        if (region.hashes[index] != hash) {
            region.hashes[index] = hash;
            region.dirty.set(index);
        }
    }

    private long hash(BufferedImage image, int x, int z) {
        long hash = 0xcbf29ce484222325L;
        image.getRGB(x, z, 16, 16, pixels, 0, 16);
        for (int pixel : pixels) hash = (hash ^ pixel) * 0x100000001b3L;
        return hash;
    }

    private static int slot(ChunkPos pos, boolean night) {
        return (night ? Regions.SLOTS : 0) | (pos.z() & 31) << 5 | pos.x() & 31;
    }

    private Region region(ChunkPos pos) {
        long packed = ChunkPos.key(pos.x() >> 5, pos.z() >> 5);
        if (lastRegion != null && packed == lastKey) return lastRegion;
        var key = new ChunkPos(pos.x() >> 5, pos.z() >> 5);
        lastKey = packed;
        lastRegion = regions.get(key);
        if (lastRegion != null) return lastRegion;
        if (regions.size() >= LIMIT) regions.pollFirstEntry()
            .getValue()
            .save();
        lastRegion = new Region(directory.resolve(key.x() + "," + key.z() + ".txt"));
        regions.put(key, lastRegion);
        return lastRegion;
    }

    public void flush() {
        for (var region : regions.values()) region.save();
    }

    private void warn(Exception error) {
        if (warned) return;
        warned = true;
        Chunker.LOG.warn("Cannot persist imported map fingerprints in " + directory, error);
    }

    private class Region {

        private final Path file;
        private final long[] hashes = new long[Regions.SLOTS * 2];
        private final BitSet dirty = new BitSet(hashes.length);
        private long bytes;

        private Region(Path file) {
            this.file = file;
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
            try {
                bytes = Files.size(file);
                if (bytes > 65536) return;
                try (var rows = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    String row;
                    while ((row = rows.readLine()) != null) {
                        try {
                            restore(row);
                        } catch (IllegalArgumentException error) {
                            // Skip corrupted lines so an interrupted append does not hide valid batches written
                            // afterward.
                            warn(error);
                        }
                    }
                }
            } catch (IOException error) {
                warn(error);
            }
        }

        private void restore(String row) {
            if (!row.startsWith("@")) {
                // Support the legacy format where older clients wrote one hexadecimal fingerprint per line.
                int at = row.indexOf(' ');
                if (at <= 0) return;
                int slot = Integer.parseInt(row.substring(0, at));
                if (slot >= 0 && slot < hashes.length) hashes[slot] = Long.parseUnsignedLong(row.substring(at + 1), 16);
                return;
            }
            var data = ByteBuffer.wrap(
                Base64.getDecoder()
                    .decode(row.substring(1)));
            int payload = data.remaining() - Integer.BYTES;
            if (payload <= 0 || payload % ENTRY_BYTES != 0 || payload > hashes.length * ENTRY_BYTES) return;
            var crc = new CRC32();
            crc.update(data.array(), 0, payload);
            if ((int) crc.getValue() != data.getInt(payload)) return;
            while (data.position() < payload) {
                int index = data.getShort() & 65535;
                long hash = data.getLong();
                if (index < hashes.length) hashes[index] = hash;
            }
        }

        private String batch() {
            var data = ByteBuffer.allocate(dirty.cardinality() * ENTRY_BYTES + Integer.BYTES);
            for (int i = dirty.nextSetBit(0); i >= 0; i = dirty.nextSetBit(i + 1)) {
                data.putShort((short) i)
                    .putLong(hashes[i]);
            }
            var crc = new CRC32();
            crc.update(data.array(), 0, data.position());
            data.putInt((int) crc.getValue());
            return "@" + Base64.getEncoder()
                .encodeToString(data.array()) + "\n";
        }

        private void save() {
            if (dirty.isEmpty()) return;
            boolean compact = bytes + (dirty.cardinality() * ENTRY_BYTES + 6) / 3 * 4 + 2 > COMPACT_BYTES;
            if (compact) {
                for (int i = 0; i < hashes.length; i++) if (hashes[i] != 0) dirty.set(i);
            }
            var text = batch();
            try {
                Files.createDirectories(directory);
                if (Files.isSymbolicLink(file)) return;
                if (compact) {
                    var staged = Files.createTempFile(directory, "fingerprints-", ".tmp");
                    try {
                        Files.writeString(staged, text, StandardCharsets.UTF_8);
                        Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } finally {
                        Files.deleteIfExists(staged);
                    }
                } else Files.writeString(
                    file,
                    text,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
                bytes = (compact ? 0 : bytes) + text.length();
                dirty.clear();
            } catch (IOException error) {
                warn(error);
            }
        }
    }
}
