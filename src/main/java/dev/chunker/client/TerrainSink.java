package dev.chunker.client;

import dev.chunker.terrain.TerrainFrame;

public interface TerrainSink extends AutoCloseable {

    int distance();

    /** Request a first pass over the vanilla view while the integrated renderer builds its own data. */
    default boolean includeLoaded() {
        return false;
    }

    boolean submit(TerrainFrame frame);

    int pending();

    @Override
    default void close() {}
}
