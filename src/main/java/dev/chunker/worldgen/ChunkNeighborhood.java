package dev.chunker.worldgen;

import dev.chunker.api.worldgen.ChunkPyramid;
import dev.chunker.api.worldgen.ChunkStatus;
import dev.chunker.area.ChunkPos;

/**
 * Project the feature halo onto Forge's positive population offset. The other half of the
 * logical region is available to detached planners only. Loaded terrain needs no new corners.
 */
public class ChunkNeighborhood {

    public static final ChunkNeighborhood GENERATE = new ChunkNeighborhood(ChunkPyramid.GENERATION);
    public static final ChunkNeighborhood LOAD = new ChunkNeighborhood(ChunkPyramid.LOADING);

    private final int width;
    private final int count;

    private ChunkNeighborhood(ChunkPyramid pyramid) {
        width = 1 + pyramid.radius(ChunkStatus.FEATURES, ChunkStatus.TERRAIN);
        count = width * width;
    }

    public int size() {
        return count;
    }

    public ChunkPos corner(ChunkPos target, int index) {
        if (index < 0 || index >= count) throw new IndexOutOfBoundsException(index);
        return index == 0 ? target : target.offset(index % width, index / width);
    }

    public boolean contains(ChunkPos target, int x, int z) {
        int dx = x - target.x(), dz = z - target.z();
        return dx >= 0 && dz >= 0 && dx < width && dz < width;
    }
}
