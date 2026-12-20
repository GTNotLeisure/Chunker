package dev.chunker.terrain;

import java.util.concurrent.Executor;

public interface PopulationPreparation {

    // Only submit detached inputs. Population must continue even if no result is ready.
    void preparePopulation(int chunkX, int chunkZ, Executor executor);
}
