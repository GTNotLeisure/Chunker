package dev.chunker.integration;

import net.minecraft.world.chunk.NibbleArray;

import dev.chunker.terrain.PackedNibbles;

public class LightStencil {

    private LightStencil() {}

    public static boolean supported(NibbleArray light) {
        return light != null && light.getClass() == NibbleArray.class
            && light instanceof PackedNibbles layout
            && layout.chunker$sectionLayout();
    }

    /** Pack neighbors in ArchaicFix queue order. All six must be in the same section. */
    public static int neighbors(NibbleArray light, int x, int y, int z, int west) {
        var data = light.data;
        int index = y << 8 | z << 4 | x;
        int pair = index >> 1;
        int shift = (x & 1) << 2;
        // Only the X neighbors use the opposite nibble.
        int other = shift ^ 4;
        return data[pair - 128] >>> shift & 15 | (data[pair + 128] >>> shift & 15) << 4
            | (data[pair - 8] >>> shift & 15) << 8
            | (data[pair + 8] >>> shift & 15) << 12
            | (data[(index + west) >> 1] >>> other & 15) << 16
            | (data[(index - west) >> 1] >>> other & 15) << 20;
    }

    public static int maximum(int neighbors) {
        int vertical = Math.max(neighbors & 15, neighbors >>> 4 & 15);
        int northSouth = Math.max(neighbors >>> 8 & 15, neighbors >>> 12 & 15);
        int eastWest = Math.max(neighbors >>> 16 & 15, neighbors >>> 20 & 15);
        return Math.max(vertical, Math.max(northSouth, eastWest));
    }
}
