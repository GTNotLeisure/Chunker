package dev.chunker.api.worldgen;

import static dev.chunker.api.worldgen.ChunkStatus.BIOMES;
import static dev.chunker.api.worldgen.ChunkStatus.EMPTY;
import static dev.chunker.api.worldgen.ChunkStatus.FEATURES;
import static dev.chunker.api.worldgen.ChunkStatus.INITIALIZE_LIGHT;
import static dev.chunker.api.worldgen.ChunkStatus.LIGHT;
import static dev.chunker.api.worldgen.ChunkStatus.NOISE_BIOMES;
import static dev.chunker.api.worldgen.ChunkStatus.SPAWN;
import static dev.chunker.api.worldgen.ChunkStatus.STRUCTURE_REFERENCES;
import static dev.chunker.api.worldgen.ChunkStatus.STRUCTURE_STARTS;
import static dev.chunker.api.worldgen.ChunkStatus.TERRAIN;

import java.util.Arrays;

/**
 * The two 26.4 dependency tables. Distances are Chebyshev distances in chunks.
 * A radius of -1 means the dependency is absent. Only direct dependencies authorize reads.
 */
public class ChunkPyramid {

    public static final ChunkPyramid GENERATION = new ChunkPyramid(true);
    public static final ChunkPyramid LOADING = new ChunkPyramid(false);

    private final int[][] direct;
    private final int[][] accumulated;

    private ChunkPyramid(boolean generating) {
        var stages = ChunkStatus.values();
        direct = new int[stages.length][stages.length];
        accumulated = new int[stages.length][stages.length];
        for (int i = 0; i < stages.length; i++) {
            Arrays.fill(direct[i], -1);
            if (i != 0) require(stages[i], stages[i - 1], 0);
        }
        if (generating) {
            require(STRUCTURE_REFERENCES, STRUCTURE_STARTS, 8);
            require(NOISE_BIOMES, EMPTY, 8);
            require(BIOMES, NOISE_BIOMES, 1);
            require(TERRAIN, STRUCTURE_STARTS, 8);
            require(FEATURES, STRUCTURE_STARTS, 8);
            require(FEATURES, TERRAIN, 1);
            require(SPAWN, FEATURES, 1);
        }
        require(LIGHT, INITIALIZE_LIGHT, 1);
        for (int i = 0; i < stages.length; i++) {
            var row = accumulated[i];
            Arrays.fill(row, -1);
            row[i] = 0;
            // A parent requested in a ring needs its entire dependency footprint in that ring.
            for (int j = 0; j < i; j++) {
                row[j] = Math.max(direct[i][j], direct[i][i - 1] + accumulated[i - 1][j]);
            }
        }
    }

    private void require(ChunkStatus target, ChunkStatus input, int radius) {
        var row = direct[target.ordinal()];
        for (int i = 0; i <= input.ordinal(); i++) row[i] = Math.max(row[i], radius);
    }

    public int radius(ChunkStatus target, ChunkStatus input) {
        return direct[target.ordinal()][input.ordinal()];
    }

    public int accumulatedRadius(ChunkStatus target, ChunkStatus input) {
        return accumulated[target.ordinal()][input.ordinal()];
    }
}
