package dev.chunker.terrain;

import static dev.chunker.terrain.TerrainFrame.COLUMNS;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public record MapSurface(short[] biomes, long[][] layers) {

    public static final int MAX_LAYERS = 8;
    public static final int MAX_BYTES = 4000;
    private static final int BIOME_BYTES = COLUMNS * Short.BYTES;
    private static final int LAYER_BYTES = COLUMNS * Long.BYTES;
    private static final ThreadLocal<Buffers> BUFFERS = ThreadLocal.withInitial(Buffers::new);

    // Detached map surfaces may be processed on different threads, so each thread keeps its own bounded scratch buffers
    // for encoding and decoding.
    private static class Buffers {

        private final ByteBuffer input = ByteBuffer.allocate(BIOME_BYTES + MAX_LAYERS * LAYER_BYTES);
        private final byte[] output = new byte[MAX_BYTES];
    }

    public MapSurface() {
        this(new short[COLUMNS], new long[MAX_LAYERS][]);
        layers[0] = new long[COLUMNS];
    }

    // Record vertical block runs through translucent blocks (such as leaves, plants, glass, and water) down to the
    // first solid surface.
    public void set(int index, int layer, long state, int top, int bottom, int light) {
        if (layers[layer] == null) layers[layer] = new long[COLUMNS];
        layers[layer][index] = (state << 24) | (long) top << 16 | (long) bottom << 8 | (light & 15);
    }

    private long run(int index, int y) {
        for (var layer : layers) {
            if (layer == null) break;
            long value = layer[index];
            if (value == 0 || y > ((value >>> 16) & 255)) break;
            if (y >= ((value >>> 8) & 255)) return value;
        }
        return 0;
    }

    public long state(int index, int y) {
        return run(index, y) >>> 24;
    }

    public int light(int index, int y) {
        return (int) run(index, y - 1) & 15;
    }

    public int height(int index) {
        return (int) (layers[0][index] >>> 16) & 255;
    }

    public int biome(int index) {
        return biomes[index] & 65535;
    }

    public long fingerprint() {
        long hash = Arrays.hashCode(biomes);
        for (var layer : layers) {
            if (layer == null) break;
            for (long value : layer) hash = (hash ^ value) * 0x100000001b3L;
        }
        return hash;
    }

    public byte[] encode(Deflater encoder) {
        int count = 1;
        while (count < MAX_LAYERS && layers[count] != null) count++;
        var buffers = BUFFERS.get();
        var input = buffers.input.clear();
        input.asShortBuffer()
            .put(biomes);
        var data = input.position(BIOME_BYTES)
            .asLongBuffer();
        for (int i = 0; i < count; i++) data.put(layers[i]);
        var output = buffers.output;
        // Drop lower translucent layers if needed so the compressed surface fits within MAX_BYTES, always preserving at
        // least the top layer.
        while (count > 0) {
            encoder.reset();
            encoder.setInput(input.array(), 0, BIOME_BYTES + count * LAYER_BYTES);
            encoder.finish();
            int length = encoder.deflate(output);
            if (encoder.finished()) return Arrays.copyOf(output, length);
            count--;
        }
        throw new IllegalStateException("Map surface exceeds compression bound");
    }

    public static MapSurface decode(byte[] compressed, Inflater decoder) throws IOException {
        decoder.reset();
        decoder.setInput(compressed);
        var input = BUFFERS.get().input.clear();
        int length;
        try {
            length = decoder.inflate(input.array());
            if (length < BIOME_BYTES + LAYER_BYTES || (length - BIOME_BYTES) % LAYER_BYTES != 0
                || !decoder.finished()
                || decoder.getRemaining() != 0) throw new IOException("Unexpected map surface length");
        } catch (DataFormatException error) {
            throw new IOException("Invalid map surface", error);
        }
        var surface = new MapSurface();
        input.asShortBuffer()
            .get(surface.biomes);
        var runs = input.position(BIOME_BYTES)
            .asLongBuffer();
        for (int i = 0; i < (length - BIOME_BYTES) / LAYER_BYTES; i++) {
            if (i > 0) surface.layers[i] = new long[COLUMNS];
            runs.get(surface.layers[i]);
        }
        return surface;
    }
}
