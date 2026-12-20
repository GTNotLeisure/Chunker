package dev.chunker.network;

import static dev.chunker.terrain.TerrainFrame.CELLS;
import static dev.chunker.terrain.TerrainFrame.COLUMNS;
import static dev.chunker.terrain.TerrainFrame.SECTIONS;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.TerrainFrame;

public class TerrainCodec {

    public static final int MAX_BYTES = 544 * 1024;
    private static final int POPULATED = 0;
    private static final int SURFACE = 1;
    private static final int PROVISIONAL = 2;
    private static final ThreadLocal<SectionCodec> SECTIONS_CODEC = ThreadLocal.withInitial(SectionCodec::new);
    private static final ThreadLocal<Encoder> ENCODER = new ThreadLocal<>();

    private TerrainCodec() {}

    public static byte[] encode(TerrainFrame frame) throws IOException {
        var encoder = ENCODER.get();
        if (encoder == null) {
            encoder = new Encoder();
            ENCODER.set(encoder);
        }
        return encoder.encode(frame);
    }

    public static void releaseWorker() {
        var encoder = ENCODER.get();
        if (encoder != null) encoder.compressor.end();
        ENCODER.remove();
        SECTIONS_CODEC.remove();
    }

    private static class Encoder {

        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream(4096);
        private final Deflater compressor = new Deflater(Deflater.BEST_SPEED);

        private byte[] encode(TerrainFrame frame) throws IOException {
            bytes.reset();
            compressor.reset();
            try (
                var out = new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(bytes, compressor)))) {
                out.writeInt(
                    frame.pos()
                        .x());
                out.writeInt(
                    frame.pos()
                        .z());
                for (int id : frame.biomes()) out.writeInt(id);
                if (frame.surface() != null) {
                    out.writeByte(SURFACE);
                    for (long column : frame.surface()) out.writeLong(column);
                    var details = frame.details();
                    out.writeShort(details == null ? 0 : details.length);
                    if (details != null) for (long span : details) out.writeLong(span);
                } else {
                    out.writeByte(frame.populated() ? POPULATED : PROVISIONAL);
                    int mask = 0;
                    for (int i = 0; i < SECTIONS; i++) if (frame.sections()[i] != null) mask |= 1 << i;
                    out.writeShort(mask);
                    var codec = SECTIONS_CODEC.get();
                    for (var section : frame.sections()) {
                        if (section == null) continue;
                        codec.write(out, section);
                    }
                }
            }
            if (bytes.size() > MAX_BYTES) throw new IOException("Terrain frame too large");
            return bytes.toByteArray();
        }
    }

    public static TerrainFrame decode(int dimension, byte[] payload) throws IOException {
        if (payload.length > MAX_BYTES) throw new IOException("Terrain frame too large");
        try (var input = new DataInputStream(
            new BufferedInputStream(new InflaterInputStream(new ByteArrayInputStream(payload))))) {
            var pos = new ChunkPos(input.readInt(), input.readInt());
            if (!pos.valid()) throw new IOException("Invalid terrain position");
            int[] biomes = new int[COLUMNS];
            for (int i = 0; i < COLUMNS; i++) biomes[i] = input.readInt();
            long[] surface = null;
            long[] details = null;
            long[][] sections = null;
            int layout = input.readUnsignedByte();
            if (layout == SURFACE) {
                surface = new long[COLUMNS];
                for (int i = 0; i < COLUMNS; i++) {
                    long value = input.readLong();
                    if ((value & 511) > 256 || ((value >>> 9) & 511) > 256 || (value >>> 58) != 0)
                        throw new IOException("Invalid column height or block state");
                    surface[i] = value;
                }
                int count = input.readUnsignedShort();
                if (count > TerrainFrame.MAX_DETAILS) throw new IOException("Too many terrain details");
                if (count > 0) {
                    details = new long[count];
                    for (int i = 0; i < count; i++) {
                        long span = input.readLong();
                        if (TerrainFrame.minY(span) > TerrainFrame.maxY(span))
                            throw new IOException("Invalid detail range");
                        details[i] = span;
                    }
                }
            } else if (layout == POPULATED || layout == PROVISIONAL) {
                int mask = input.readUnsignedShort();
                sections = new long[SECTIONS][];
                var codec = SECTIONS_CODEC.get();
                for (int sy = 0; sy < SECTIONS; sy++) {
                    if ((mask & (1 << sy)) == 0) continue;
                    sections[sy] = codec.read(input);
                }
            } else throw new IOException("Unknown terrain layout");
            if (input.read() != -1) throw new IOException("Trailing terrain data");
            return new TerrainFrame(dimension, pos, biomes, surface, sections, details, layout == POPULATED);
        }
    }

    /**
     * Per-worker reusable codec with its own scratch buffers. A palette size of zero indicates
     * that the section is stored in raw, unpaletted form.
     */
    private static class SectionCodec {

        private final ByteBuffer buffer = ByteBuffer.allocate(CELLS * Long.BYTES);
        private final long[] palette = new long[256];
        private final int[] slots = new int[1024];

        private void write(DataOutputStream out, long[] cells) throws IOException {
            Arrays.fill(slots, 0);
            var indices = buffer.array();
            int count = 0, index = 0;
            for (int i = 0; i < CELLS; i++) {
                long value = cells[i];
                if (i == 0 || value != cells[i - 1]) {
                    int slot = (int) ((value * 0x9E3779B97F4A7C15L) >>> 54);
                    while (slots[slot] != 0 && palette[slots[slot] - 1] != value)
                        slot = (slot + 1) & (slots.length - 1);
                    if (slots[slot] == 0) {
                        if (count == palette.length) {
                            out.writeShort(0);
                            buffer.asLongBuffer()
                                .put(cells);
                            out.write(indices);
                            return;
                        }
                        palette[count] = value;
                        slots[slot] = ++count;
                    }
                    index = slots[slot] - 1;
                }
                indices[i] = (byte) index;
            }
            out.writeShort(count);
            for (int i = 0; i < count; i++) out.writeLong(palette[i]);
            if (count > 1) out.write(indices, 0, CELLS);
        }

        private long[] read(DataInputStream input) throws IOException {
            int count = input.readUnsignedShort();
            if (count > palette.length) throw new IOException("Invalid palette size");
            var cells = new long[CELLS];
            var indices = buffer.array();
            if (count == 0) {
                input.readFully(indices);
                buffer.asLongBuffer()
                    .get(cells);
                for (long value : cells) check(value);
                return cells;
            }
            for (int i = 0; i < count; i++) {
                palette[i] = input.readLong();
                check(palette[i]);
            }
            if (count == 1) Arrays.fill(cells, palette[0]);
            else {
                input.readFully(indices, 0, CELLS);
                for (int i = 0; i < CELLS; i++) {
                    int index = indices[i] & 255;
                    if (index >= count) throw new IOException("Invalid palette index");
                    cells[i] = palette[index];
                }
            }
            return cells;
        }

        private static void check(long value) throws IOException {
            if ((value >>> 48) != 0) throw new IOException("Invalid voxel");
        }
    }
}
