package dev.chunker.api.worldgen;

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

    /** A radius of -1 forbids block writes. */
    public int writeRadius() {
        return writeRadius;
    }
}
