package dev.chunker.terrain;

import dev.chunker.area.ChunkPos;

/**
 * Owned snapshot handed from the server thread to the codec. A surface has one height and material per column.
 * A voxel frame retains sections, metadata, skylight and emitted light, without entities or tile NBT.
 * Only snapshots of populated chunks can replace a renderer's saved terrain. Previews may use either layout.
 */
public record TerrainFrame(int dimension, ChunkPos pos, int[] biomes, long[] surface, long[][] sections, long[] details,
    boolean populated) {

    public static final int COLUMNS = 256;
    public static final int SECTIONS = 16;
    public static final int CELLS = 4096;
    public static final int MAX_DETAILS = 4096;

    public TerrainFrame(int dimension, ChunkPos pos, int[] biomes, long[] surface, long[][] sections) {
        this(dimension, pos, biomes, surface, sections, null, false);
    }

    public TerrainFrame(int dimension, ChunkPos pos, int[] biomes, long[] surface, long[][] sections, long[] details) {
        this(dimension, pos, biomes, surface, sections, details, false);
    }

    public TerrainFrame {
        if (!pos.valid() || biomes.length != COLUMNS
            || (surface == null) == (sections == null)
            || populated && sections == null) throw new IllegalArgumentException("Invalid terrain frame");
        if (surface != null && surface.length != COLUMNS || sections != null && sections.length != SECTIONS)
            throw new IllegalArgumentException("Invalid terrain dimensions");
        if (details != null) {
            if (surface == null || details.length > MAX_DETAILS)
                throw new IllegalArgumentException("Invalid detail count");
            for (long span : details) {
                if (minY(span) > maxY(span)) throw new IllegalArgumentException("Invalid detail range");
            }
        }
        if (sections != null) {
            for (long[] section : sections) {
                if (section != null && section.length != CELLS) throw new IllegalArgumentException("Invalid section");
            }
        }
    }

    // Keep 24 block ID bits and 16 metadata bits for extended registries.
    public static long state(int id, int metadata) {
        return ((long) (id & 0xFFFFFF) << 16) | (metadata & 0xFFFF);
    }

    public static long voxel(long state, int sky, int light) {
        return state << 8 | (sky & 15) << 4 | (light & 15);
    }

    public static long column(long state, int height, int water) {
        return state << 18 | (long) (height + 1) << 9 | (water + 1);
    }

    /** A run of one material in a column. Later runs may overlay earlier ones. */
    public static long span(int index, int minY, int maxY, long state) {
        if (index < 0 || index >= COLUMNS || minY < 0 || maxY > 255 || minY > maxY)
            throw new IllegalArgumentException("Invalid detail range");
        return state << 24 | (long) maxY << 16 | minY << 8 | index;
    }

    public static int minY(long span) {
        return (int) (span >>> 8) & 255;
    }

    public static int maxY(long span) {
        return (int) (span >>> 16) & 255;
    }

    public static int id(long state) {
        return (int) (state >>> 16) & 0xFFFFFF;
    }

    public static int meta(long state) {
        return (int) state & 0xFFFF;
    }
}
