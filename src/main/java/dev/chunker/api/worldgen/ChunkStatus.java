package dev.chunker.api.worldgen;

/** Logical generation order. Only TERRAIN and FEATURES may produce block changes. */
public enum ChunkStatus {

    EMPTY,
    STRUCTURE_STARTS,
    STRUCTURE_REFERENCES,
    NOISE_BIOMES,
    BIOMES,
    TERRAIN(0),
    FEATURES(1),
    INITIALIZE_LIGHT,
    LIGHT,
    SPAWN,
    FULL;

    private final int writeRadius;

    ChunkStatus() {
        this(-1);
    }

    ChunkStatus(int writeRadius) {
        this.writeRadius = writeRadius;
    }

    public int writeRadius() {
        return writeRadius;
    }
}
