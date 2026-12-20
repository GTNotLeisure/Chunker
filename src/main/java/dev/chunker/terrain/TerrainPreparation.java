package dev.chunker.terrain;

import java.util.concurrent.Executor;

public interface TerrainPreparation {

    // Start speculative terrain preparation asynchronously; callers may load another chunk first and must never block
    // waiting on this work.
    void prepareTerrain(int chunkX, int chunkZ, Executor executor);
}
