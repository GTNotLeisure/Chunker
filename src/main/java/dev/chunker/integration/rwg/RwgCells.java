package dev.chunker.integration.rwg;

import java.util.Random;

import rwg2.util.CellNoise;

public class RwgCells {

    // Temperature, humidity and biome selection alternate between different parts of the same field.
    private final Window[] windows = new Window[8];
    private int count, next;
    private long seed, offset;

    public float noise(CellNoise noise, double x, double z, double frequency) {
        if (!supported(noise, x, z, frequency)) return noise.noise(x, z, frequency);
        var window = sample(noise.getSeed(), x, z);
        return (float) window.firstValue;
    }

    public void sampleTwo(CellNoise noise, double x, double z, double frequency, double[] output) {
        if (!supported(noise, x, z, frequency)) {
            noise.sampleTwo2D(x, z, frequency, output);
            return;
        }
        var window = sample(noise.getSeed(), x, z);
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

    private Window sample(long worldSeed, double x, double z) {
        if (count == 0 || seed != worldSeed) {
            seed = worldSeed;
            offset = new Random(seed).nextLong();
            count = next = 0;
        }
        // RWG assigns zero and exact negative integers to the preceding cell.
        int centerX = x > 0D ? (int) x : (int) x - 1;
        int centerZ = z > 0D ? (int) z : (int) z - 1;
        for (int i = 0; i < count; i++) {
            var window = windows[i];
            if (window.centerX == centerX && window.centerZ == centerZ) return window.nearest(x, z);
        }
        var window = windows[next];
        if (window == null) windows[next] = window = new Window();
        if (count < windows.length) count++;
        next = (next + 1) % windows.length;
        window.fill(centerX, centerZ, seed, offset);
        return window.nearest(x, z);
    }

    private static class Window {

        private final double[] pointX = new double[25];
        private final double[] pointZ = new double[25];
        private final double[] values = new double[25];
        private int centerX, centerZ;
        private double lastX, lastZ;
        private double firstDistanceSquared, secondDistanceSquared, firstValue, secondValue;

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

        private Window nearest(double x, double z) {
            // The border query normally follows a temperature query at exactly the same position.
            if (x == lastX && z == lastZ) return this;
            double first = Double.POSITIVE_INFINITY, second = Double.POSITIVE_INFINITY;
            int nearest = 0, runnerUp = 0;
            for (int i = 0; i < pointX.length; i++) {
                double dx = pointX[i] - x, dz = pointZ[i] - z;
                double distance = dx * dx + dz * dz;
                if (distance < first) {
                    second = first;
                    runnerUp = nearest;
                    first = distance;
                    nearest = i;
                } else if (distance < second) {
                    second = distance;
                    runnerUp = i;
                }
            }
            firstDistanceSquared = first;
            firstValue = values[nearest];
            secondDistanceSquared = second;
            secondValue = values[runnerUp];
            lastX = x;
            lastZ = z;
            return this;
        }
    }
}
