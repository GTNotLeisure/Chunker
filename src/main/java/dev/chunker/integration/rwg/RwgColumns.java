package dev.chunker.integration.rwg;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

public class RwgColumns {

    private static final int HEIGHT = 256;
    private static final int SEA = 62;
    private static final Block[] PROFILE = new Block[HEIGHT * 2];
    private static final Block[] SUBMERGED = new Block[2 * (SEA + 1)];

    static {
        Arrays.fill(PROFILE, 0, HEIGHT, Blocks.stone);
        Arrays.fill(PROFILE, HEIGHT, PROFILE.length, Blocks.air);
        Arrays.fill(SUBMERGED, 0, SEA + 1, Blocks.stone);
        Arrays.fill(SUBMERGED, SEA + 1, SUBMERGED.length, Blocks.water);
    }

    private RwgColumns() {}

    public static int fill(Block[] blocks, int column, float height) {
        int start = column * HEIGHT;
        int top = Math.max(-1, Math.min(HEIGHT - 1, (int) height));
        // Copy a 256-block slice from the prefilled template so the column has the exact number of stone blocks
        // followed by air.
        if (top >= SEA) {
            System.arraycopy(PROFILE, HEIGHT - 1 - top, blocks, start, HEIGHT);
            return top;
        }
        System.arraycopy(SUBMERGED, SEA - top, blocks, start, SEA + 1);
        System.arraycopy(PROFILE, HEIGHT, blocks, start + SEA + 1, HEIGHT - SEA - 1);
        return SEA;
    }
}
