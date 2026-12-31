package dev.chunker.integration;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

import net.minecraft.block.Block;
import net.minecraft.block.BlockDirt;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockGravel;
import net.minecraft.block.BlockSand;
import net.minecraft.block.BlockStaticLiquid;
import net.minecraft.block.BlockStone;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import dev.chunker.api.worldgen.ChunkStatus;
import dev.chunker.api.worldgen.GenerationStep;
import dev.chunker.api.worldgen.WorldGenRegion;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.GeneratedChunk;
import dev.chunker.terrain.InitialSection;

/** Prepare dark ranges on detached byte planes. Only the server can validate or use a range. */
public class LightSources {

    private static final int WIDTH = 64;
    private static final int CANDIDATES = 1 | 1 << 1 | 1 << 2 | 1 << 3 | 1 << 7 | 1 << 9 | 1 << 12 | 1 << 13;
    private static final GenerationStep.Snapshot<byte[][], LightSources> SOURCES = GenerationStep
        .<byte[][], LightSources>registerSnapshot(
            "chunker:initial_light_sources",
            ChunkStatus.INITIALIZE_LIGHT,
            world -> true,
            List.of(),
            LightSources::new)
        .captureOnLoad(LightSources::generationInput);
    private static final GenerationStep.Snapshot<byte[][], LightSources> RESTORED = GenerationStep
        .<byte[][], LightSources>registerLoadingSnapshot(
            "chunker:restored_light_sources",
            ChunkStatus.INITIALIZE_LIGHT,
            world -> true,
            List.of(),
            LightSources::new)
        .captureOnLoad(LightSources::restoreInput);
    private static final byte[] ZERO = new byte[4096];
    private static final byte[] STONE = new byte[4096];
    private static final short[] AIR_MASK = new short[4096 / WIDTH];
    private static final short[] STONE_MASK = new short[4096 / WIDTH];

    static {
        Arrays.fill(STONE, (byte) 1);
        Arrays.fill(AIR_MASK, (short) 1);
        Arrays.fill(STONE_MASK, (short) 2);
    }

    private static final LongAdder SKIPPED = new LongAdder();

    private final byte[][] planes;
    private final short[][] masks;

    private LightSources(WorldGenRegion region, byte[][] input) {
        planes = input;
        masks = new short[input.length][];
        for (int layer = 0; layer < input.length && !region.cancelled(); layer++) {
            var ids = input[layer];
            if (ids == null) continue;
            if (ids == STONE || ids == ZERO) {
                masks[layer] = ids == STONE ? STONE_MASK : AIR_MASK;
                continue;
            }
            var ranges = new short[ids.length / WIDTH];
            for (int start = 0; start < ids.length; start += WIDTH) {
                int mask = 0;
                for (int i = start; i < start + WIDTH; i++) {
                    int id = ids[i] & 255;
                    if (id > 13 || (CANDIDATES & 1 << id) == 0) {
                        mask = 0;
                        break;
                    }
                    mask |= 1 << id;
                }
                ranges[start / WIDTH] = (short) mask;
            }
            masks[layer] = ranges;
        }
    }

    public static GenerationStep.Snapshot<byte[][], LightSources> plans() {
        return SOURCES;
    }

    public static GenerationStep.Snapshot<byte[][], LightSources> restoredPlans() {
        return RESTORED;
    }

    public static long skippedCells() {
        return SKIPPED.sum();
    }

    public static void loaded(Chunk chunk) {
        var input = generationInput(chunk);
        if (input != null) SOURCES.submit(chunk.worldObj, chunk.xPosition, chunk.zPosition, input);
    }

    public static void restored(Chunk chunk) {
        var input = restoreInput(chunk);
        if (input != null) RESTORED.submit(chunk.worldObj, chunk.xPosition, chunk.zPosition, input);
    }

    private static byte[][] generationInput(Chunk chunk) {
        if (chunk.getClass() != Chunk.class || chunk.isTerrainPopulated
            || !(chunk instanceof GeneratedChunk generated)
            || !generated.chunker$generated()
            || ChunkAccess.populationBatch(chunk.worldObj) == null) return null;
        return capture(chunk);
    }

    private static byte[][] restoreInput(Chunk chunk) {
        return chunk.getClass() == Chunk.class && !chunk.isLightPopulated ? capture(chunk) : null;
    }

    private static byte[][] capture(Chunk chunk) {
        if (!BuriedLight.supported()) return null;
        var sections = chunk.getBlockStorageArray();
        if (sections.length != 16) return null;
        var input = new byte[sections.length][];
        boolean found = false;
        for (int i = 0; i < sections.length; i++) {
            var section = sections[i];
            if (section == null || section.getClass() != ExtendedBlockStorage.class
                || !(section instanceof InitialSection view)) continue;
            // Uniform sections can share private constants without lending the live storage to a worker.
            if (view.chunker$matchesSources(STONE, 0, STONE.length)) input[i] = STONE;
            else if (view.chunker$matchesSources(ZERO, 0, ZERO.length)) input[i] = ZERO;
            else input[i] = view.chunker$sourceBytes();
            found |= input[i] != null;
        }
        return found ? input : null;
    }

    /** Never keep a live plane or validated emission across a callback. */
    public int advance(InitialSection section, int layer, int index) {
        if ((index & (WIDTH - 1)) != 0 || layer >= masks.length || masks[layer] == null) return index;
        var ranges = masks[layer];
        int start = index;
        int checked = 0;
        while (index < 4096) {
            int mask = ranges[index / WIDTH];
            if (mask == 0 || !section.chunker$matchesSources(planes[layer], index, index + WIDTH)) break;
            int remaining = mask & ~checked;
            while (remaining != 0) {
                int id = Integer.numberOfTrailingZeros(remaining);
                if (!dark(id)) return count(start, index);
                remaining &= remaining - 1;
            }
            checked |= mask;
            index += WIDTH;
        }
        return count(start, index);
    }

    private static int count(int start, int end) {
        if (end != start) SKIPPED.add(end - start);
        return end;
    }

    private static boolean dark(int id) {
        var block = Block.getBlockById(id);
        if (id == 0) return block == Blocks.air;
        return block != null && dark(block);
    }

    public static boolean dark(Block block) {
        var type = block.getClass();
        return (type == BlockStone.class || type == BlockDirt.class
            || type == BlockGrass.class
            || type == BlockStaticLiquid.class
            || SectionStorage.stillWater(block)
            || type == BlockSand.class
            || type == BlockGravel.class
            || type == Block.class) && block.getLightValue() == 0;
    }

    public static boolean clearHigh(ExtendedBlockStorage section, NibbleArray low, int start, int end) {
        return SectionStorage.clearHigh(section, low, start, end);
    }
}
