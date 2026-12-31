package dev.chunker.api.worldgen;

import java.util.Optional;

import net.minecraft.world.chunk.Chunk;

/** Read loaded chunks only during server-side capture. Never retain the region, chunks or their arrays. */
public interface PopulationRegion {

    Chunk center();

    /** Relative chunk offsets in [-1, 1]. An unavailable or out-of-world neighbor returns empty. */
    Optional<Chunk> chunk(int offsetX, int offsetZ);
}
