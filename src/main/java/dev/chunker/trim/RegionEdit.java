package dev.chunker.trim;

import static dev.chunker.storage.Regions.HEADER;
import static dev.chunker.storage.Regions.SECTOR;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.BitSet;

import dev.chunker.area.ChunkPos;
import dev.chunker.storage.ChunkMetadata;
import dev.chunker.storage.Regions;
import dev.chunker.trim.OfflineTrim.Options;

public record RegionEdit(Path file, long length, long modified, BitSet erase) {

    public static RegionEdit plan(Path path, Options options) throws IOException {
        var region = ChunkPos.fromRegion(
            path.getFileName()
                .toString());
        long modified = Files.getLastModifiedTime(path)
            .toMillis();
        long length = Files.size(path);
        if (length < HEADER || length % SECTOR != 0 || length / SECTOR > 0x1000000L)
            throw new IOException("Invalid region size: " + path);
        var header = Regions.header(path);
        int next = 2;
        var erase = new BitSet();
        try (var channel = FileChannel.open(path, StandardOpenOption.READ)) {
            for (int slot : Regions.physicalOrder(header)) {
                int address = header.getInt(4 * slot);
                int start = address >>> 8;
                int count = Regions.sectors(channel, address);
                if (count == 0 || start < next || start + count > length / SECTOR)
                    throw new IOException("Overlapping or invalid sectors: " + path);
                next = start + count;
                var pos = Regions.position(region, slot);
                if (!pos.valid()) throw new IOException("Invalid region coordinates: " + path);
                if (options.compact()) continue;
                if (options.area()
                    .contains(pos.x(), pos.z()) != options.inside()) continue;
                long timestamp = Integer.toUnsignedLong(header.getInt(SECTOR + 4 * slot));
                if (options.cutoff() >= 0 && (timestamp == 0 || timestamp > options.cutoff())) continue;
                if (options.inhabited() >= 0) {
                    long ticks = ChunkMetadata.inhabitedTime(channel, address);
                    if (ticks < 0 || ticks > options.inhabited()) continue;
                }
                erase.set(slot);
            }
        }
        return new RegionEdit(path, length, modified, erase);
    }

    public void verify(Path backup) throws IOException {
        if (Files.size(file) != length || Files.getLastModifiedTime(file)
            .toMillis() != modified || Files.mismatch(file, backup) != -1)
            throw new IOException("Region changed: " + file);
    }

    public void rewrite(Path backup, Path target) throws IOException {
        var header = Regions.header(backup);
        try (var source = FileChannel.open(backup, StandardOpenOption.READ);
            var output = FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            int sector = 2;
            output.position(HEADER);
            for (int slot : Regions.physicalOrder(header)) {
                int address = header.getInt(slot * 4);
                if (erase.get(slot)) {
                    header.putInt(slot * 4, 0);
                    header.putInt(SECTOR + slot * 4, 0);
                    continue;
                }
                int count = Regions.sectors(source, address);
                Regions.copy(source, output, address, count);
                header.putInt(slot * 4, sector << 8 | Math.min(255, count));
                sector += count;
            }
            output.position(0);
            while (header.hasRemaining()) output.write(header);
            output.force(true);
        }
    }
}
