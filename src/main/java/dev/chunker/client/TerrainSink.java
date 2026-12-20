package dev.chunker.client;

import dev.chunker.terrain.TerrainFrame;

public interface TerrainSink extends AutoCloseable {

    int distance();

    /**
     * Returns whether the server should also send chunks within the vanilla loaded view while the
     * integrated distant renderer is still building its own data.
     */
    default boolean includeLoaded() {
        return false;
    }

    boolean submit(TerrainFrame frame);

    int pending();

    @Override
    default void close() {}
}
