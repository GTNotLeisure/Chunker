package dev.chunker.terrain;

import net.minecraft.world.WorldServer;

import dev.chunker.area.ChunkPos;

@FunctionalInterface
public interface PreviewSource {

    TerrainFrame sample(int dimension, ChunkPos pos);

    /** Checked on the owner thread before reusing a sampler across ticks. */
    default boolean valid(WorldServer world) {
        return true;
    }

    /** Opt in only for independent samplers safe to invoke concurrently without world or registry access. */
    @FunctionalInterface
    interface Detached extends PreviewSource {
    }

    /** Identical positions can share an encoded frame until this source is invalidated. */
    @FunctionalInterface
    interface Reusable extends Detached {
    }
}
