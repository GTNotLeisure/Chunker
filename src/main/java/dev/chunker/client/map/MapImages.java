package dev.chunker.client.map;

import java.util.BitSet;
import java.util.concurrent.ExecutorService;

import net.minecraft.client.Minecraft;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;

public interface MapImages extends AutoCloseable {

    boolean active(Minecraft game);

    default ExecutorService executor() {
        return null;
    }

    /** Called on the client thread before processing a run of tiles from the same region. */
    default boolean ready(ChunkPos pos) {
        return true;
    }

    default BitSet wanted(ChunkPos region, BitSet saved, boolean overwrite) {
        return overwrite ? saved : missing(region, saved);
    }

    default BitSet missing(ChunkPos region, BitSet saved) {
        return saved;
    }

    boolean paint(ChunkPos pos, MapSurface surface, boolean overwrite, boolean refresh);

    default void finish() {}

    @Override
    default void close() {}
}
