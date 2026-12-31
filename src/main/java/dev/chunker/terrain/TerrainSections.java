package dev.chunker.terrain;

import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;

import net.minecraft.block.Block;
import net.minecraft.block.BlockAir;
import net.minecraft.block.BlockDirt;
import net.minecraft.block.BlockDynamicLiquid;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockGravel;
import net.minecraft.block.BlockSand;
import net.minecraft.block.BlockStaticLiquid;
import net.minecraft.block.BlockStone;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import dev.chunker.integration.SectionStorage;

/** A worker owns this buffer until the terrain pass completes. Only the owner can reconcile and publish it. */
public class TerrainSections {

    private static final byte[] ZERO = new byte[65536];
    private static final LongAdder INSTALLED = new LongAdder();
    private static final LongAdder CORRECTED = new LongAdder();

    private final byte[][] planes = new byte[16][4096];
    private final int[] counts = new int[16];
    private final int[] ticks = new int[16];
    private final ExtendedBlockStorage[] staged = new ExtendedBlockStorage[16];
    private Block[] expected;
    private int used, stone;

    // These IDs are predictions. Never call a registry, a block method or a world from the terrain worker.
    private static int id(Block block) {
        if (block == Blocks.stone) return 1;
        if (block == Blocks.air || block == null) return 0;
        if (block == Blocks.water) return 9;
        if (block == Blocks.bedrock) return 7;
        if (block == Blocks.dirt) return 3;
        if (block == Blocks.grass) return 2;
        if (block == Blocks.sand) return 12;
        if (block == Blocks.gravel) return 13;
        if (block == Blocks.lava) return 11;
        if (block == Blocks.flowing_lava) return 10;
        if (block == Blocks.flowing_water) return 8;
        return -1;
    }

    private static int ticking(int id) {
        return (1 << 2 | 1 << 8 | 1 << 10 | 1 << 11) >>> id & 1;
    }

    // Initialize on the first owner-side check. The class of a block instance cannot change, but its
    // registry mapping and tick flag can. Replacements always miss this identity table.
    private static class Palette {

        private static final Block[] BLOCKS = new Block[14];

        static {
            accept(0, Blocks.air, BlockAir.class);
            accept(1, Blocks.stone, BlockStone.class);
            accept(2, Blocks.grass, BlockGrass.class);
            accept(3, Blocks.dirt, BlockDirt.class);
            accept(7, Blocks.bedrock, Block.class);
            if (SectionStorage.flowingWater(Blocks.flowing_water)) BLOCKS[8] = Blocks.flowing_water;
            if (SectionStorage.stillWater(Blocks.water)) BLOCKS[9] = Blocks.water;
            accept(10, Blocks.flowing_lava, BlockDynamicLiquid.class);
            accept(11, Blocks.lava, BlockStaticLiquid.class);
            accept(12, Blocks.sand, BlockSand.class);
            accept(13, Blocks.gravel, BlockGravel.class);
        }

        private static void accept(int id, Block block, Class<?> type) {
            if (block.getClass() == type) BLOCKS[id] = block;
        }
    }

    private static boolean supported(int id) {
        var block = Palette.BLOCKS[id];
        return block != null && Block.getBlockById(id) == block
            && id(block) == id
            && Block.getIdFromBlock(block) == id
            && block.getTickRandomly() == (ticking(id) != 0);
    }

    /** The input is a private, immutable prediction for the lifetime of this pass. */
    public void prepare(Block[] prediction) {
        expected = null;
        if (prediction.length != ZERO.length) return;
        used = 1;
        stone = 0;
        Arrays.fill(counts, 0);
        Arrays.fill(ticks, 0);
        for (int column = 0; column < 256; column++) {
            int base = (column & 15) << 4 | column >> 4;
            int cursor = column << 8;
            for (int layer = 0; layer < 16; layer++) {
                var plane = planes[layer];
                for (int slot = base; slot < 4096; slot += 256) {
                    int id = id(prediction[cursor++]);
                    if (id < 0) return;
                    plane[slot] = (byte) id;
                    used |= 1 << id;
                    if (id == 0) continue;
                    counts[layer]++;
                    ticks[layer] += ticking(id);
                    if (id == 1) stone++;
                }
            }
        }
        expected = prediction;
    }

    /** Resolve only vanilla states with side-effect-free tick checks and a verified low ID. */
    public static int liveId(Block block) {
        int id = id(block);
        return id >= 0 && block != null
            && block == Palette.BLOCKS[id]
            && Block.getIdFromBlock(block) == id
            && Block.getBlockById(id) == block
            && block.getTickRandomly() == (ticking(id) != 0) ? id : -1;
    }

    public static boolean simple(int id) {
        if (id < 0 || id >= Palette.BLOCKS.length) return false;
        var block = Palette.BLOCKS[id];
        // The original setter only resolves the previous ID in the forward direction.
        return block != null && Block.getBlockById(id) == block && block.getTickRandomly() == (ticking(id) != 0);
    }

    public static int tickChange(int before, int after) {
        return ticking(after) - ticking(before);
    }

    /** A negative result leaves every destination slot untouched. Zero means no stone, one means stone. */
    public int install(Block[] blocks, byte[] metadata, ExtendedBlockStorage[] destination, boolean sky) {
        var prediction = expected;
        expected = null;
        if (prediction == null || blocks.length != ZERO.length
            || destination.length != 16
            || !SectionStorage.supportsLocalIds()
            || !Arrays.equals(metadata, ZERO)) return -1;
        for (var section : destination) if (section != null) return -1;
        // Caves, structures and Forge events may have replaced any cell. Compare identities, never modded equals.
        int changes = 0;
        for (int i = 0; i < blocks.length; i++) {
            if (blocks[i] == prediction[i]) continue;
            int replacement = id(blocks[i]);
            if (replacement < 0) return -1;
            int layer = i >> 4 & 15;
            int slot = (i & 15) << 8 | (i >> 8 & 15) << 4 | i >> 12;
            int before = planes[layer][slot];
            planes[layer][slot] = (byte) replacement;
            counts[layer] += Integer.signum(replacement) - Integer.signum(before);
            ticks[layer] += ticking(replacement) - ticking(before);
            if (before == 1) stone--;
            if (replacement == 1) stone++;
            used |= 1 << replacement;
            changes++;
        }
        for (int mask = used; mask != 0; mask &= mask - 1) {
            if (!supported(Integer.numberOfTrailingZeros(mask))) return -1;
        }
        // Construct privately so a failed layout check cannot expose partially initialized storage.
        try {
            int installed = 0;
            for (int i = 0; i < 16; i++) {
                if (counts[i] == 0) continue;
                var section = new ExtendedBlockStorage(i << 4, sky);
                if (!(section instanceof InitialSection fresh)
                    || !fresh.chunker$install(planes[i], counts[i], ticks[i])) return -1;
                staged[i] = section;
                installed++;
            }
            System.arraycopy(staged, 0, destination, 0, 16);
            INSTALLED.add(installed);
            CORRECTED.add(changes);
            return stone == 0 ? 0 : 1;
        } finally {
            Arrays.fill(staged, null);
        }
    }

    public static long installedSections() {
        return INSTALLED.sum();
    }

    public static long correctedCells() {
        return CORRECTED.sum();
    }
}
