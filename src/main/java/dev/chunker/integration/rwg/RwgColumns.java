package dev.chunker.integration.rwg;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

public class RwgColumns {

    private static final int HEIGHT = 256;
    private static final int SEA = 62;
    private static final Block[] PROFILE = new Block[HEIGHT * 2];

    static {
        Arrays.fill(PROFILE, 0, HEIGHT, Blocks.stone);
        Arrays.fill(PROFILE, HEIGHT, PROFILE.length, Blocks.air);
    }

    private RwgColumns() {}

    public static int fill(Block[] blocks, int column, float height) {
        int start = column * HEIGHT;
        int top = Math.max(-1, Math.min(HEIGHT - 1, (int) height));
        // A sliding slice contains exactly the requested number of stone blocks followed by air.
        System.arraycopy(PROFILE, HEIGHT - 1 - top, blocks, start, HEIGHT);
        if (top < SEA) Arrays.fill(blocks, start + top + 1, start + SEA + 1, Blocks.water);
        return Math.max(top, SEA);
    }
}
