package dev.chunker.integration;

import java.util.Iterator;
import java.util.NoSuchElementException;

import ganymedes01.etfuturum.core.utils.Utils;
import ganymedes01.etfuturum.core.utils.helpers.BlockPos;
import ganymedes01.etfuturum.core.utils.helpers.BlockPos.MutableBlockPos;

public class GeodeScan {

    private static final double[] INVERSE_ROOTS = new double[2048];

    static {
        // Each axis contributes the square of a half-integer. The point offset is integral.
        for (int i = 0; i < INVERSE_ROOTS.length; i++) INVERSE_ROOTS[i] = Utils.invSqrt(i + 0.75D);
    }

    private GeodeScan() {}

    public static double inverseRoot(double distance) {
        int index = (int) distance;
        if (index >= 0 && index < INVERSE_ROOTS.length && distance == index + 0.75D) return INVERSE_ROOTS[index];
        return Utils.invSqrt(distance);
    }

    // The geode loop copies retained budding positions before advancing the cursor.
    public static Iterable<BlockPos> positions(BlockPos start, BlockPos end) {
        int minX = Math.min(start.getX(), end.getX());
        int minY = Math.min(start.getY(), end.getY());
        int minZ = Math.min(start.getZ(), end.getZ());
        int maxX = Math.max(start.getX(), end.getX());
        int maxY = Math.max(start.getY(), end.getY());
        int maxZ = Math.max(start.getZ(), end.getZ());
        return () -> new Cursor(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static class Cursor implements Iterator<BlockPos> {

        private final MutableBlockPos position = new MutableBlockPos();
        private final int minX, minY, maxX, maxY, maxZ;
        private int x, y, z;
        private boolean available = true;

        private Cursor(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            x = minX;
            y = minY;
            z = minZ;
        }

        @Override
        public boolean hasNext() {
            return available;
        }

        @Override
        public BlockPos next() {
            if (!available) throw new NoSuchElementException();
            position.setPos(x, y, z);
            if (x < maxX) {
                x++;
            } else if (y < maxY) {
                x = minX;
                y++;
            } else if (z < maxZ) {
                x = minX;
                y = minY;
                z++;
            } else {
                available = false;
            }
            return position;
        }
    }
}
