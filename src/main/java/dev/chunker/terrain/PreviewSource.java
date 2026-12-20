package dev.chunker.terrain;

import net.minecraft.world.WorldServer;

import dev.chunker.area.ChunkPos;

@FunctionalInterface
public interface PreviewSource {

    TerrainFrame sample(int dimension, ChunkPos pos);

    /**
     * Checked on the owner thread before reusing this sampler across ticks.
     */
    default boolean valid(WorldServer world) {
        return true;
    }

    /**
     * Marker for independent samplers that are safe to invoke concurrently without accessing the world or live
     * registries.
     */
    @FunctionalInterface
    interface Detached extends PreviewSource {
    }

    /**
     * Marker indicating that identical chunk positions can share a cached encoded frame until this source becomes
     * invalid.
     */
    @FunctionalInterface
    interface Reusable extends Detached {
    }
}
