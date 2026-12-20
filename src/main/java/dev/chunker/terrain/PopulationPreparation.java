package dev.chunker.terrain;

import java.util.concurrent.Executor;

public interface PopulationPreparation {

    // Submit only thread-safe, detached work; chunk population must still succeed even if the background preparation
    // has not finished.
    void preparePopulation(int chunkX, int chunkZ, Executor executor);
}
