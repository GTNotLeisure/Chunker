package dev.chunker.terrain;

import java.util.List;
import java.util.concurrent.Executor;

import net.minecraft.world.chunk.IChunkProvider;

import dev.chunker.area.ChunkPos;

public interface TerrainPreparation {

    interface Windowed extends TerrainPreparation {

        // The provider is for owner-thread identity checks only. Tasks receive detached inputs.
        boolean prepareWindow(IChunkProvider provider, List<ChunkPos> required, Executor executor);

        void releaseWindow();
    }

    default int terrainWindow() {
        return 1;
    }

    // Start speculative terrain preparation asynchronously; callers may load another chunk first and must never block
    // waiting on this work.
    void prepareTerrain(int chunkX, int chunkZ, Executor executor);
}
