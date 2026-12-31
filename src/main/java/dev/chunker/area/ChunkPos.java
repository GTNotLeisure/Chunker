package dev.chunker.area;

import java.util.regex.Pattern;

public record ChunkPos(int x, int z) {

    public static final int LIMIT = 1_875_000;
    private static final Pattern REGION = Pattern.compile("r\\.(-?[0-9]+)\\.(-?[0-9]+)\\.mca");

    public static ChunkPos fromRegion(String name) {
        var matcher = REGION.matcher(name);
        if (!matcher.matches()) throw new IllegalArgumentException(name);
        return new ChunkPos(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
    }

    public static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    public long key() {
        return key(x, z);
    }

    public boolean valid() {
        return x >= -LIMIT && x < LIMIT && z >= -LIMIT && z < LIMIT;
    }

    public boolean validRegion() {
        return x >= (-LIMIT >> 5) && x <= ((LIMIT - 1) >> 5) && z >= (-LIMIT >> 5) && z <= ((LIMIT - 1) >> 5);
    }

    public ChunkPos offset(int dx, int dz) {
        return new ChunkPos(x + dx, z + dz);
    }

    public long distanceSquared(int toX, int toZ) {
        long dx = (long) x - toX;
        long dz = (long) z - toZ;
        return dx * dx + dz * dz;
    }
}
