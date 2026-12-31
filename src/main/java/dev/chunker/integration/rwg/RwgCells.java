package dev.chunker.integration.rwg;

import java.util.Random;

import rwg2.util.CellNoise;

public class RwgCells {

    private static final double SQRT_TWO = Math.sqrt(2D);

    // Keep a small ring of cached windows because temperature, humidity, and biome lookups alternate across different
    // areas of the same noise field.
    private final Window[] windows = new Window[8];
    private int count, next;
    private long seed, offset;

    public float noise(CellNoise noise, double x, double z, double frequency) {
        if (!supported(noise, x, z, frequency)) return noise.noise(x, z, frequency);
        var window = sample(noise.getSeed(), x, z, false);
        return (float) window.firstValue;
    }

    public void sampleTwo(CellNoise noise, double x, double z, double frequency, double[] output) {
        if (!supported(noise, x, z, frequency)) {
            noise.sampleTwo2D(x, z, frequency, output);
            return;
        }
        var window = sample(noise.getSeed(), x, z, false);
        output[0] = Math.sqrt(window.firstDistanceSquared);
        output[1] = window.firstValue;
        output[2] = Math.sqrt(window.secondDistanceSquared);
        output[3] = window.secondValue;
    }

    private static boolean supported(CellNoise noise, double x, double z, double frequency) {
        return noise.getClass() == CellNoise.class && !noise.isUseDistance()
            && noise.getDistanceMethod() == 0
            && frequency == 1D
            && Math.abs(x) < Integer.MAX_VALUE - 3D
            && Math.abs(z) < Integer.MAX_VALUE - 3D;
    }

    public double borderGap(long worldSeed, double x, double z) {
        var window = sample(worldSeed, x, z, false);
        return normalized(window.secondDistanceSquared) - normalized(window.firstDistanceSquared);
    }

    public boolean dry(long worldSeed, double x, double z, double tunnelWidth, double junctionWidth) {
        var window = sample(worldSeed, x, z, true);
        double nearest = normalized(window.firstDistanceSquared);
        return border(normalized(window.secondDistanceSquared) - nearest, tunnelWidth) == 0f
            && border(normalized(window.thirdDistanceSquared) - nearest, junctionWidth) == 0f;
    }

    public void river(long worldSeed, double x, double z, float[] tunnels, float[] junctions, int index) {
        var window = sample(worldSeed, x, z, true);
        double nearest = normalized(window.firstDistanceSquared);
        // Both native methods normalize before subtracting. Preserve the final float negation, including -0.0f.
        tunnels[index] = -border(normalized(window.secondDistanceSquared) - nearest, 9D / 1250D);
        junctions[index] = -border(normalized(window.thirdDistanceSquared) - nearest, 60D / 1250D);
    }

    private static double normalized(double squared) {
        // Normalize each distance before subtracting to match RWG's floating-point rounding.
        return Math.sqrt(squared) / SQRT_TWO;
    }

    public static float border(double gap, double width) {
        return gap < width ? (float) (gap / width) - 1f : 0f;
    }

    private Window sample(long worldSeed, double x, double z, boolean junction) {
        if (count == 0 || seed != worldSeed) {
            seed = worldSeed;
            offset = new Random(seed).nextLong();
            count = next = 0;
        }
        // Match RWG's cell flooring, which assigns zero and exact negative integers to the previous cell.
        int centerX = x > 0D ? (int) x : (int) x - 1;
        int centerZ = z > 0D ? (int) z : (int) z - 1;
        for (int i = 0; i < count; i++) {
            var window = windows[i];
            if (window.centerX == centerX && window.centerZ == centerZ) return window.nearest(x, z, junction);
        }
        var window = windows[next];
        if (window == null) windows[next] = window = new Window();
        if (count < windows.length) count++;
        next = (next + 1) % windows.length;
        window.fill(centerX, centerZ, seed, offset);
        return window.nearest(x, z, junction);
    }

    private static class Window {

        private final double[] pointX = new double[25];
        private final double[] pointZ = new double[25];
        private final double[] values = new double[25];
        private int centerX, centerZ;
        private double lastX, lastZ;
        private double firstDistanceSquared, secondDistanceSquared, thirdDistanceSquared;
        private double firstValue, secondValue;
        private boolean hasThird;

        private void fill(int x, int z, long seed, long offset) {
            centerX = x;
            centerZ = z;
            lastX = Double.NaN;
            int i = 0;
            for (int cz = z - 2; cz <= z + 2; cz++) {
                for (int cx = x - 2; cx <= x + 2; cx++) {
                    pointX[i] = cx + CellNoise.valueNoise2D(cx, cz, seed);
                    pointZ[i] = cz + CellNoise.valueNoise2D(cx, cz, offset);
                    values[i] = CellNoise.valueNoise2D((int) Math.floor(pointX[i]), (int) Math.floor(pointZ[i]), seed);
                    i++;
                }
            }
        }

        private Window nearest(double x, double z, boolean junction) {
            // Reuse the cached distances when the same position is queried again (for example, a border check right
            // after a temperature lookup).
            if (x == lastX && z == lastZ && (!junction || hasThird)) return this;
            double first = Double.POSITIVE_INFINITY, second = first, third = first;
            int nearest = 0, runnerUp = 0;
            for (int i = 0; i < pointX.length; i++) {
                double dx = pointX[i] - x, dz = pointZ[i] - z;
                double distance = dx * dx + dz * dz;
                if (distance < first) {
                    third = second;
                    second = first;
                    runnerUp = nearest;
                    first = distance;
                    nearest = i;
                } else if (distance < second) {
                    third = second;
                    second = distance;
                    runnerUp = i;
                } else if (junction && distance < third) third = distance;
            }
            firstDistanceSquared = first;
            firstValue = values[nearest];
            secondDistanceSquared = second;
            secondValue = values[runnerUp];
            thirdDistanceSquared = third;
            hasThird = junction;
            lastX = x;
            lastZ = z;
            return this;
        }
    }
}
