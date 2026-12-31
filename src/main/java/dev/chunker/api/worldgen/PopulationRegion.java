package dev.chunker.api.worldgen;

import java.util.Optional;

import net.minecraft.world.chunk.Chunk;

/**
 * Read-only access during a server-side population capture. Copy what the planner needs and never retain
 * the region, chunks or their arrays. Queries consult the loaded index and cannot request a neighbor.
 */
public interface PopulationRegion {

    Chunk center();

    /** Relative chunk offsets in [-1, 1]. An unavailable or out-of-world neighbor returns empty. */
    Optional<Chunk> chunk(int offsetX, int offsetZ);
}
