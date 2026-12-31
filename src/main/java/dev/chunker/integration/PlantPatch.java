package dev.chunker.integration;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.block.BlockAir;
import net.minecraft.block.BlockDirt;
import net.minecraft.block.BlockFlower;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockGravel;
import net.minecraft.block.BlockMushroom;
import net.minecraft.block.BlockSand;
import net.minecraft.block.BlockStaticLiquid;
import net.minecraft.block.BlockStone;
import net.minecraft.block.BlockTallGrass;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import dev.chunker.server.ChunkAccess;
import dev.chunker.server.ChunkAccess.Batch;
import dev.chunker.terrain.InitialSection;

public class PlantPatch {

    private static final ThreadLocal<Scatter> SCATTERS = ThreadLocal.withInitial(Scatter::new);

    private PlantPatch() {}

    public static int resume(World world, Random random, int x, int y, int z, int index, int limit, Block plant) {
        if (index >= limit || y < 4 || y > 251) return index;
        var batch = ChunkAccess.populationBatch(world);
        if (batch == null) return index;
        var support = support(plant);
        if (index == 0 && support != Support.UNKNOWN
            && batch.emptyScatter(world, x, y, z)
            && PlantOffsets.advanceEmpty(random, limit)) return limit;
        return index + skip(batch, random, limit - index, x, y, z, support, false);
    }

    // Water reeds use nextInt(2) for Y. The first native stack establishes the exact plant and metadata.
    public static int reeds(World world, Random random, int x, int y, int z, int index, Block plant) {
        if (index >= 128 || y < 3 || y > 253) return index;
        var batch = ChunkAccess.populationBatch(world);
        if (batch == null) return index;
        var support = plant == null || Blocks.air.getClass() != BlockAir.class ? Support.UNKNOWN : Support.REED;
        return index + skip(batch, random, 128 - index, x, y, z, support, true);
    }

    private static int skip(Batch batch, Random random, int attempts, int x, int y, int z, Support support,
        boolean reeds) {
        var scatter = SCATTERS.get();
        if (scatter.batch != null) return 0;
        scatter.batch = batch;
        try {
            return reeds ? PlantOffsets.skipReeds(random, attempts, x, y, z, scatter, support)
                : PlantOffsets.skipRejected(random, attempts, x, y, z, scatter, support);
        } finally {
            scatter.clear();
        }
    }

    // A single callback-free run spans at most two chunks per axis. Their coordinate parities are unique,
    // even across zero. The first uncertain candidate ends the run and discards all four references.
    private static class Scatter {

        private Batch batch;
        private ExtendedBlockStorage[] first, second, third, fourth;
        private int occupiedIds;

        private void clear() {
            first = second = third = fourth = null;
            occupiedIds = 0;
            batch = null;
        }

        private ExtendedBlockStorage[] sections(int x, int z) {
            int slot = (x >> 4 & 1) | (z >> 3 & 2);
            var sections = switch (slot) {
                case 0 -> first;
                case 1 -> second;
                case 2 -> third;
                default -> fourth;
            };
            if (sections != null) return sections;
            var chunk = batch.loadedColumn(x, z);
            if (chunk == null) return null;
            sections = chunk.getBlockStorageArray();
            switch (slot) {
                case 0 -> first = sections;
                case 1 -> second = sections;
                case 2 -> third = sections;
                default -> fourth = sections;
            }
            return sections;
        }

        private boolean blocked(int id) {
            int bit = id < 32 ? 1 << id : 0;
            if ((occupiedIds & bit) != 0) return true;
            if (!occupied(Block.getBlockById(id))) return false;
            occupiedIds |= bit;
            return true;
        }
    }

    private enum Support implements PlantOffsets.Rejection<Scatter> {

        UNKNOWN,
        EMPTY_ONLY,
        REED,
        BELOW,
        EITHER;

        @Override
        public boolean rejects(Scatter scatter, int x, int y, int z) {
            var sections = scatter.sections(x, z);
            int localX = x & 15, localZ = z & 15;
            int layer = y >> 4, localY = y & 15;
            if (sections == null || layer >= sections.length) return false;
            var section = sections[layer];
            if (section == null) {
                if (this == UNKNOWN || this == EMPTY_ONLY) return false;
                // A missing section already proves that all supports within it are air.
                if (localY != 0 && (this != EITHER || localY != 15)) return true;
            } else {
                if (section.getClass() != ExtendedBlockStorage.class) return false;
                if (SectionStorage.supportsLocalIds() && section instanceof InitialSection view) {
                    int slot = localY << 8 | localZ << 4 | localX;
                    if (this == UNKNOWN || this == EMPTY_ONLY) {
                        int id = view.chunker$localId(slot);
                        if (id >= 0) return id != 0 && scatter.blocked(id);
                    } else if (localY > 0 && (this != EITHER || localY < 15)) {
                        int column = view.chunker$plantColumn(slot, this == EITHER);
                        if (column >= 0) {
                            if ((column & 4095) != 0) return scatter.blocked(column);
                            if (Block.getBlockById(0) != Blocks.air) return false;
                            return column == 0 || this == REED && rejectsReedSupport(Block.getBlockById(column >>> 12));
                        }
                    }
                }
            }
            var target = section == null ? Blocks.air : ExtendedBlocks.read(section, localX, localY, localZ);
            if (target != Blocks.air) return occupied(target);
            if (this == UNKNOWN || this == EMPTY_ONLY) return false;
            var below = localY == 0 ? peek(sections, localX, y - 1, localZ)
                : section == null ? Blocks.air : ExtendedBlocks.read(section, localX, localY - 1, localZ);
            if (this == REED) return rejectsReedSupport(below);
            // Hanging roots need the ceiling. Do not assume a particular ItemStack damage value.
            if (below != Blocks.air) return false;
            if (this == BELOW) return true;
            if (localY == 15) return peek(sections, localX, y + 1, localZ) == Blocks.air;
            return section == null || ExtendedBlocks.read(section, localX, localY + 1, localZ) == Blocks.air;
        }
    }

    // Never execute a custom storage implementation while peeking ahead of the actual random stream.
    private static Block peek(ExtendedBlockStorage[] sections, int x, int y, int z) {
        int layer = y >> 4;
        if (layer >= sections.length) return null;
        var section = sections[layer];
        if (section == null) return Blocks.air;
        return section.getClass() == ExtendedBlockStorage.class ? ExtendedBlocks.read(section, x, y & 15, z) : null;
    }

    private static Support support(Block plant) {
        if (plant == null || Blocks.air.getClass() != BlockAir.class) return Support.UNKNOWN;
        var type = plant.getClass();
        if (type == BlockFlower.class || type == BlockTallGrass.class
            || type == BlockMushroom.class && (plant == Blocks.brown_mushroom || plant == Blocks.red_mushroom))
            return Support.BELOW;
        if (plant == Blocks.deadbush) return Support.EMPTY_ONLY;
        return switch (type.getName()) {
            case "biomesoplenty.common.blocks.BlockBOPFoliage", "biomesoplenty.common.blocks.BlockBOPFlower", "biomesoplenty.common.blocks.BlockBOPFlower2" -> Support.BELOW;
            case "biomesoplenty.common.blocks.BlockBOPPlant" -> Support.EITHER;
            default -> Support.UNKNOWN;
        };
    }

    private static boolean rejectsReedSupport(Block below) {
        // Keep modded substrates on the original world path, including contextual reads.
        return below == Blocks.air || below != Blocks.water && occupied(below);
    }

    private static boolean occupied(Block target) {
        // Only audited types have a side-effect-free, negative isAir result. Other blocks
        // must see the fully advanced Random in their callbacks.
        if (target == null) return false;
        var type = target.getClass();
        return type == BlockStone.class || type == BlockDirt.class
            || type == BlockGrass.class
            || SectionStorage.stillWater(target)
            || type == BlockStaticLiquid.class && target == Blocks.lava
            || type == BlockSand.class
            || type == BlockGravel.class;
    }
}
