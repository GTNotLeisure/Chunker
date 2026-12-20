package dev.chunker.client.dh;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.BiomeGenBase;

import com.seibel.distanthorizons.api.enums.config.EDhApiWorldCompressionMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.common.wrappers.block.BiomeWrapper;
import com.seibel.distanthorizons.common.wrappers.block.BlockStateWrapper;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.util.objects.DataCorruptedException;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;

import dev.chunker.Chunker;
import dev.chunker.terrain.TerrainFrame;

public class DistantColumns {

    private static final int HEIGHT = TerrainFrame.SECTIONS * 16;
    private static final int PALETTE_SIZE = 4096;
    private final ILevelWrapper level;
    private final long[] keys = new long[PALETTE_SIZE];
    private final BlockStateWrapper[] blocks = new BlockStateWrapper[PALETTE_SIZE];
    private final int[] first = new int[TerrainFrame.COLUMNS];
    private final int[] next = new int[TerrainFrame.MAX_DETAILS];
    private final long[] column = new long[HEIGHT + 1];
    private final long stone = TerrainFrame.voxel(TerrainFrame.state(Block.getIdFromBlock(Blocks.stone), 0), 0, 0);
    private final long water = TerrainFrame.voxel(TerrainFrame.state(Block.getIdFromBlock(Blocks.water), 0), 0, 0);
    private int airStart;
    private int stoneEnd;
    private boolean warnedAboutIds;

    public DistantColumns(ILevelWrapper level) {
        this.level = level;
        column[HEIGHT] = level.hasSkyLight() ? 240 : 0;
    }

    public void write(FullDataSourceV2 target, TerrainFrame frame) throws DataCorruptedException {
        int baseX = (frame.pos()
            .x() * 16) & (FullDataSourceV2.WIDTH - 1);
        int baseZ = (frame.pos()
            .z() * 16) & (FullDataSourceV2.WIDTH - 1);
        boolean surface = frame.surface() != null;
        // Previews of the Nether and End also use full voxel sections, so only populated chunks should upgrade existing
        // terrain.
        var step = frame.populated() ? EDhApiWorldGenerationStep.FEATURES : EDhApiWorldGenerationStep.DOWN_SAMPLED;
        int previous = target.columnGenerationSteps.getByte(FullDataSourceV2.relativePosToIndex(baseX, baseZ));
        if (previous != EDhApiWorldGenerationStep.EMPTY.value && previous > step.value) return;
        if (surface) indexDetails(frame.details());
        else {
            airStart = HEIGHT;
            stoneEnd = 0;
            while (airStart > 0 && frame.sections()[(airStart - 1) >>> 4] == null) airStart -= 16;
            Arrays.fill(column, airStart, HEIGHT, 0);
        }
        var registry = BiomeGenBase.getBiomeGenArray();
        for (int i = 0; i < TerrainFrame.COLUMNS; i++) {
            if (surface) surface(frame.surface()[i], frame.details(), i);
            else voxels(frame.sections(), i);
            int biomeId = frame.biomes()[i];
            var biome = biomeId >= 0 && biomeId < registry.length ? registry[biomeId] : null;
            var tint = BiomeWrapper.getBiomeWrapper(biome == null ? BiomeGenBase.plains : biome, level);
            int x = baseX + (i & 15), z = baseZ + (i >>> 4);
            var points = target.getColumnAtRelPos(x, z);
            points.clear();
            for (int top = HEIGHT; top > 0;) {
                // Skip uniform air at the top and solid stone at the bottom instead of iterating over all 256 blocks.
                int bottom = Math.min(top - 1, airStart);
                long state = column[bottom] >>> 8;
                while (bottom > stoneEnd && (column[bottom - 1] >>> 8) == state) bottom--;
                if (bottom < stoneEnd || bottom == stoneEnd && (stone >>> 8) == state) bottom = 0;
                int id = target.mapping.addIfNotPresentAndGetId(tint, block(state));
                // Distant Horizons reads light from just above each vertical run and recalculates skylight after
                // merging the section.
                int light = (int) column[top] & 255;
                points
                    .add(FullDataPointUtil.encode(id, top - bottom, bottom, (byte) (light & 15), (byte) (light >>> 4)));
                top = bottom;
            }
            target.setSingleColumn(points, x, z, step, EDhApiWorldCompressionMode.MERGE_SAME_BLOCKS);
        }
        target.isEmpty = false;
        target.applyToParent = true;
    }

    private void indexDetails(long[] details) {
        Arrays.fill(first, -1);
        if (details == null) return;
        // Insert in reverse so traversing the linked list preserves the original overlay order of leaves, trunks, and
        // surface blocks.
        for (int i = details.length - 1; i >= 0; i--) {
            int index = (int) details[i] & 255;
            next[i] = first[index];
            first[index] = i;
        }
    }

    private void surface(long surface, long[] details, int index) {
        int land = (int) (surface >>> 9) & 511;
        int sea = (int) surface & 511;
        stoneEnd = Math.max(0, land - 1);
        airStart = Math.max(land, sea);
        if (land > 0) {
            Arrays.fill(column, 0, land - 1, stone);
            column[land - 1] = (surface >>> 18) << 8;
        }
        if (sea > land) Arrays.fill(column, land, sea, water);
        Arrays.fill(column, airStart, HEIGHT, 0);
        for (int i = first[index]; i >= 0; i = next[i]) {
            long span = details[i];
            int bottom = TerrainFrame.minY(span), top = TerrainFrame.maxY(span) + 1;
            stoneEnd = Math.min(stoneEnd, bottom);
            airStart = Math.max(airStart, top);
            Arrays.fill(column, bottom, top, (span >>> 24) << 8);
        }
    }

    private void voxels(long[][] sections, int index) {
        for (int sy = 0; sy < (airStart >>> 4); sy++) {
            var cells = sections[sy];
            int base = sy << 4;
            if (cells == null) Arrays.fill(column, base, base + 16, 0);
            else for (int y = 0; y < 16; y++) column[base + y] = cells[(y << 8) | index];
        }
    }

    private BlockStateWrapper block(long state) {
        if (state == 0) return BlockStateWrapper.AIR;
        int id = TerrainFrame.id(state), meta = TerrainFrame.meta(state);
        int slot = (id * 31 + meta) & (PALETTE_SIZE - 1);
        if (keys[slot] == state) return blocks[slot];
        // Distant Horizons on 1.7.10 packs a 16-bit block ID and 16-bit metadata into one int, so IDs above 65535
        // cannot be stored.
        if (id > 0xFFFF) {
            if (!warnedAboutIds) {
                warnedAboutIds = true;
                Chunker.LOG.warn("Distant Horizons cannot represent block ID {}. Using stone for oversized IDs.", id);
            }
            id = Block.getIdFromBlock(Blocks.stone);
            meta = 0;
        }
        var resolved = Block.getBlockById(id);
        var block = resolved == null || resolved == Blocks.air ? BlockStateWrapper.AIR
            : BlockStateWrapper.fromBlockState(resolved, meta, level);
        keys[slot] = state;
        blocks[slot] = block;
        return block;
    }
}
