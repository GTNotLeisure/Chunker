package dev.chunker.terrain;

import java.util.concurrent.Executor;

public interface TerrainPreparation {

    // The caller may load a different chunk first. Never wait for speculative samples.
    void prepareTerrain(int chunkX, int chunkZ, Executor executor);
}
