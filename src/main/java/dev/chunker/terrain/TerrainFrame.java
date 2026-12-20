package dev.chunker.terrain;

import dev.chunker.area.ChunkPos;

/**
 * Immutable terrain snapshot passed from the server thread to the encoder.
 * A surface frame stores one height and material per column, while a voxel frame preserves full 3D sections,
 * metadata, skylight, and block light without entities or tile-entity NBT.
 * Only populated chunk snapshots may replace saved terrain in a renderer; previews can use either layout.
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

    // Pack 24 bits for the block ID and 16 bits for metadata to support extended block registries.
    public static long state(int id, int metadata) {
        return ((long) (id & 0xFFFFFF) << 16) | (metadata & 0xFFFF);
    }

    public static long voxel(long state, int sky, int light) {
        return state << 8 | (sky & 15) << 4 | (light & 15);
    }

    public static long column(long state, int height, int water) {
        return state << 18 | (long) (height + 1) << 9 | (water + 1);
    }

    /**
     * Encodes a vertical run of a single block state within a column; later spans may overlay earlier ones.
     */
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
