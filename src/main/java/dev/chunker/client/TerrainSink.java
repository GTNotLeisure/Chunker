package dev.chunker.client;

import dev.chunker.terrain.TerrainFrame;

public interface TerrainSink extends AutoCloseable {

    int distance();

    /** Request loaded chunks while the distant renderer builds its own data. */
    default boolean includeLoaded() {
        return false;
    }

    boolean submit(TerrainFrame frame);

    int pending();

    @Override
    default void close() {}
}
