package dev.chunker.terrain;

import dev.chunker.area.ChunkPos;

@FunctionalInterface
public interface PreviewSource {

    TerrainFrame sample(int dimension, ChunkPos pos);

    /** Opt in only for independent samplers safe to invoke concurrently without world or registry access. */
    @FunctionalInterface
    interface Detached extends PreviewSource {
    }
}
