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

    /** Samplers must support concurrent calls without accessing the world or live registries. */
    @FunctionalInterface
    interface Detached extends PreviewSource {
    }

    /** Frames for the same position may be cached until this source becomes invalid. */
    @FunctionalInterface
    interface Reusable extends Detached {
    }
}
