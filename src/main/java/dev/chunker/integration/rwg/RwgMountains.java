package dev.chunker.integration.rwg;

import rwg2.biomes.realistic.RealisticBiomeBase;
import rwg2.biomes.realistic.land.RealisticBiomeMountainChain;

public class RwgMountains {

    private static final int WIDTH = 21;
    private static final int STEP = 8;
    // The central sample lies at (8, 8) relative to the northwest block.
    private static final int ORIGIN = STEP - (WIDTH / 2) * STEP;
    public static final int SAMPLES = WIDTH * WIDTH;
    private static final int RADIUS = 48;
    private static final int RANGE = RADIUS * RADIUS;
    private static final float[] WEIGHTS = weights();

    private final int[] sampleX = new int[SAMPLES];
    private final int[] sampleZ = new int[SAMPLES];
    private int count;

    private static float[] weights() {
        var values = new float[RANGE + 1];
        for (int d = 0; d < RANGE; d++) values[d] = 1f - (float) Math.sqrt(d) / RADIUS;
        return values;
    }

    public void prepare(int[] biomes) {
        count = 0;
        for (int i = 0; i < biomes.length; i++) {
            if (!(RealisticBiomeBase.getBiome(biomes[i]) instanceof RealisticBiomeMountainChain)) continue;
            int x = ORIGIN + i / WIDTH * STEP;
            int z = ORIGIN + i % WIDTH * STEP;
            if (x <= -RADIUS || z <= -RADIUS || x >= 15 + RADIUS || z >= 15 + RADIUS) continue;
            sampleX[count] = x;
            sampleZ[count++] = z;
        }
    }

    public float influence(int x, int z) {
        // The maximum weight is attained at the nearest grid point. All squared distances are exact integers.
        int nearest = RANGE;
        for (int i = 0; i < count; i++) {
            int dx = sampleX[i] - x, dz = sampleZ[i] - z;
            nearest = Math.min(nearest, dx * dx + dz * dz);
        }
        return WEIGHTS[nearest];
    }
}
