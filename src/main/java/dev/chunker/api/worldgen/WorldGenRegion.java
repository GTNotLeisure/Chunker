package dev.chunker.api.worldgen;

/** A read-only view of declared stage outputs. Coordinates are absolute chunk coordinates. */
public interface WorldGenRegion {

    GenerationWorld world();

    ChunkStatus status();

    /** The dependency table for this task. A restore never grants a generation write radius. */
    default ChunkPyramid pyramid() {
        return ChunkPyramid.GENERATION;
    }

    int chunkX();

    int chunkZ();

    /** A retired computation has no consumers left and can stop its expensive loops. */
    default boolean cancelled() {
        return false;
    }

    /** Obtain an earlier result. An undeclared input or out-of-range coordinate is an error. */
    <T> T get(GenerationStep<T> input, int x, int z);

    /** Acquire a private write buffer. The caller publishes the sealed plan as part of its output. */
    default BlockPlan.Builder blocks() {
        if (pyramid() == ChunkPyramid.LOADING) throw new IllegalStateException("Read-only loading region");
        return new BlockPlan.Builder(status(), chunkX(), chunkZ());
    }

    /** Read and write only the supplied detached sections. Each write is immediately visible to this builder. */
    default BlockPlan.Builder blocks(SectionSnapshot... sections) {
        if (pyramid() == ChunkPyramid.LOADING) throw new IllegalStateException("Read-only loading region");
        return new BlockPlan.Builder(status(), chunkX(), chunkZ(), sections);
    }
}
