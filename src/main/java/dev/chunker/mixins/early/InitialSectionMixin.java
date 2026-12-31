package dev.chunker.mixins.early;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import dev.chunker.integration.LightSources;
import dev.chunker.integration.SectionStorage;
import dev.chunker.terrain.InitialSection;
import dev.chunker.terrain.PackedNibbles;
import dev.chunker.terrain.TerrainSections;

@Mixin(ExtendedBlockStorage.class)
public abstract class InitialSectionMixin implements InitialSection {

    @Shadow
    private byte[] blockLSBArray;
    @Shadow
    private NibbleArray blockMSBArray;
    @Shadow
    private NibbleArray blockMetadataArray;
    @Shadow
    private int blockRefCount;
    @Shadow
    private int tickRefCount;

    @Override
    public boolean chunker$install(byte[] ids, int blocks, int ticking) {
        if (blockRefCount != 0 || tickRefCount != 0
            || blocks <= 0
            || blocks > 4096
            || ticking < 0
            || ticking > blocks
            || ids.length != 4096
            || !chunker$byteIdsOnly()
            || !(blockMetadataArray instanceof PackedNibbles layout)
            || blockMetadataArray.getClass() != NibbleArray.class
            || !layout.chunker$sectionLayout()) return false;
        System.arraycopy(ids, 0, blockLSBArray, 0, ids.length);
        blockRefCount = blocks;
        tickRefCount = ticking;
        return true;
    }

    @Override
    public boolean chunker$writeBlock(int slot, Block block) {
        if ((slot & ~4095) != 0 || !SectionStorage.supportsLocalIds()) return false;
        // Re-read after onBlockPreDestroy. A nested placement can change this ID or add high planes.
        int before = chunker$localId(slot);
        if (!TerrainSections.simple(before)) return false;
        int after = TerrainSections.liveId(block);
        if (after < 0) return false;
        // Both IDs fit in a byte, so any installed high nibble for this slot is already zero.
        blockLSBArray[slot] = (byte) after;
        blockRefCount += Integer.signum(after) - Integer.signum(before);
        tickRefCount += TerrainSections.tickChange(before, after);
        return true;
    }

    // The source is column-major. Consecutive Y values are 256 bytes apart in section storage.
    // Stop before a nonzero cell, a metadata write or a block that can trigger a callback.
    @Override
    public int chunker$placeStoneRun(int x, int z, Block[] blocks, byte[] metadata, int offset) {
        return chunker$uniform(x, z, blocks, metadata, offset, Blocks.stone, (byte) 1);
    }

    @Override
    public int chunker$placeBaseRun(int x, int z, Block[] blocks, byte[] metadata, int offset) {
        var block = blocks[offset];
        if (block != Blocks.bedrock && block != Blocks.water) return 0;
        return chunker$uniform(x, z, blocks, metadata, offset, block, (byte) (block == Blocks.bedrock ? 7 : 9));
    }

    @Unique
    private int chunker$uniform(int x, int z, Block[] blocks, byte[] metadata, int offset, Block block, byte id) {
        var ids = blockLSBArray;
        if (blockMSBArray != null || ids == null || ids.length != 4096 || block.getTickRandomly()) return 0;
        int slot = (offset & 15) << 8 | z << 4 | x;
        int cursor = offset;
        while (slot < 4096 && blocks[cursor] == block && metadata[cursor] == 0 && ids[slot] == 0) {
            ids[slot] = id;
            cursor++;
            slot += 256;
        }
        int count = cursor - offset;
        blockRefCount += count;
        return count;
    }

    @Override
    public boolean chunker$placeStone(int x, int y, int z) {
        // Fall back if the section uses extended block IDs, since a high ID can have a zero low byte.
        if (blockMSBArray != null || blockLSBArray == null || Blocks.stone.getTickRandomly()) return false;
        int index = y << 8 | z << 4 | x;
        if (blockLSBArray[index] != 0) return false;
        blockLSBArray[index] = 1;
        blockRefCount++;
        return true;
    }

    @Override
    public boolean chunker$byteIdsOnly() {
        // EndlessIDs rejects vanilla array getters. Its decoder stops at the first absent plane.
        return blockMSBArray == null && blockLSBArray != null && blockLSBArray.length == 4096;
    }

    @Override
    public int chunker$localId(int slot) {
        var low = blockMSBArray;
        int id = blockLSBArray[slot] & 255;
        if (low == null) return id;
        if (!SectionStorage.twelveBit((ExtendedBlockStorage) (Object) this, low)) return -1;
        return id | (low.data[slot >> 1] >>> ((slot & 1) << 2) & 15) << 8;
    }

    @Override
    public boolean chunker$airColumn(int slot, boolean ceiling) {
        var ids = blockLSBArray;
        if (ids[slot] != 0 || ids[slot - 256] != 0 || ceiling && ids[slot + 256] != 0) return false;
        var low = blockMSBArray;
        if (low == null) return true;
        if (!SectionStorage.twelveBit((ExtendedBlockStorage) (Object) this, low)) return false;
        int i = slot >> 1;
        int bits = low.data[i] | low.data[i - 128];
        if (ceiling) bits |= low.data[i + 128];
        return (bits & 15 << ((slot & 1) << 2)) == 0;
    }

    @Override
    public int chunker$plantColumn(int slot, boolean ceiling) {
        var ids = blockLSBArray;
        if (ids == null || ids.length != 4096 || slot < 256 || slot >= (ceiling ? 3840 : 4096)) return -1;
        int target = ids[slot] & 255;
        var low = blockMSBArray;
        int pair = slot >> 1, shift = (slot & 1) << 2;
        if (low != null) {
            if (!SectionStorage.twelveBit((ExtendedBlockStorage) (Object) this, low)) return -1;
            target |= (low.data[pair] >>> shift & 15) << 8;
        }
        if (target != 0) return target;
        int supports = ids[slot - 256];
        if (ceiling) supports |= ids[slot + 256];
        supports &= 255;
        if (low != null) {
            int bits = low.data[pair - 128];
            if (ceiling) bits |= low.data[pair + 128];
            supports |= (bits >>> shift & 15) << 8;
        }
        return supports << 12;
    }

    @Override
    public int chunker$firstCandidate(int column, int start, int end, int first, int second, int contextual) {
        var ids = blockLSBArray;
        if (ids == null || ids.length != 4096) return start;
        // Upper planes can only disqualify a match. Leave every alias to the native decoder.
        for (int y = start; y < end; y++) {
            int id = ids[y << 8 | column] & 255;
            if (id == first || id == second || id == contextual) return y;
        }
        return end;
    }

    @Override
    public byte[][] chunker$copyStates() {
        return SectionStorage
            .copy((ExtendedBlockStorage) (Object) this, blockLSBArray, blockMSBArray, blockMetadataArray);
    }

    @Override
    public boolean chunker$matchesStates(byte[][] states) {
        return SectionStorage
            .matches((ExtendedBlockStorage) (Object) this, blockLSBArray, blockMSBArray, blockMetadataArray, states);
    }

    @Override
    public int chunker$nextSource(int index) {
        var ids = blockLSBArray;
        if (ids == null || ids.length != 4096) return index;
        // The caller has verified the live air and stone mappings and stone emission.
        if (blockMSBArray != null) {
            // One extended block can leave high planes installed for the entire section. Retry at
            // row boundaries only, so even a long run of high-ID aliases takes bounded work.
            if ((index & 15) != 0) return index;
            int end = Math.min(index + 64, ids.length);
            int next = index;
            while (next < end && (ids[next] & 0xfe) == 0) next++;
            next &= ~1;
            if (next - index < 8) return index;
            return LightSources.clearHigh((ExtendedBlockStorage) (Object) this, blockMSBArray, index, next) ? next
                : index;
        }
        while (index < ids.length && (ids[index] & 0xfe) == 0) index++;
        return index;
    }

    @Override
    public byte[] chunker$sourceBytes() {
        var ids = blockLSBArray;
        return ids != null && ids.length == 4096 ? ids.clone() : null;
    }

    @Override
    public boolean chunker$matchesSources(byte[] snapshot, int start, int end) {
        var ids = blockLSBArray;
        return ids != null && ids.length == 4096
            && ((start | end) & 1) == 0
            && Arrays.equals(ids, start, end, snapshot, start, end)
            && (blockMSBArray == null
                || LightSources.clearHigh((ExtendedBlockStorage) (Object) this, blockMSBArray, start, end));
    }

    @Override
    public int chunker$nextOreCandidate(int x, int y, int z, int end) {
        var ids = blockLSBArray;
        if (ids == null || ids.length != 4096) return z;
        int slot = y << 8 | z << 4 | x;
        var low = blockMSBArray;
        if (low != null) {
            // A modded block elsewhere in this section need not disable negative reads for the entire vein.
            if (!SectionStorage.twelveBit((ExtendedBlockStorage) (Object) this, low)) return z;
            int mask = 15 << ((x & 1) << 2);
            while (z < end) {
                int id = ids[slot];
                if ((id != 0 && id != 3 && id != 13) || (low.data[slot >> 1] & mask) != 0) break;
                z++;
                slot += 16;
            }
            return z;
        }
        while (z < end) {
            int id = ids[slot];
            if (id != 0 && id != 3 && id != 13) break;
            z++;
            slot += 16;
        }
        return z;
    }

    @Override
    public boolean chunker$mayContain(int id) {
        // All supported block ID layouts store the low byte directly; a low-byte match falls back to the native lookup.
        if (blockLSBArray == null || blockLSBArray.length != 4096) return true;
        if (id > 255 && blockMSBArray == null) return false;
        for (byte value : blockLSBArray) {
            if (value == (byte) id) return true;
        }
        return false;
    }

    @Override
    public boolean chunker$mayContain(int id, int metadata) {
        var blocks = blockLSBArray;
        var values = blockMetadataArray;
        if (blocks == null || blocks.length != 4096
            || values == null
            || values.getClass() != NibbleArray.class
            || values.data == null
            || values.data.length != 2048) return true;
        // Vanilla and EndlessIDs store the same low ID byte and metadata nibble. A match still requires a full lookup.
        for (int index = 0; index < blocks.length; index++) {
            if (blocks[index] == (byte) id && values.get(index & 15, index >> 8, index >> 4 & 15) == (metadata & 15))
                return true;
        }
        return false;
    }
}
