package dev.chunker.terrain;

import java.util.concurrent.atomic.AtomicBoolean;

public interface GeneratedChunk {

    boolean chunker$generated();

    // Only the server stores or resets the token. It must have no reference back to this chunk.
    default AtomicBoolean chunker$publication() {
        return null;
    }

    default void chunker$publication(AtomicBoolean token) {}
}
