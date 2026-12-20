package dev.chunker.mixins.early;

import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import dev.chunker.terrain.InitialSection;

@Mixin(ExtendedBlockStorage.class)
public abstract class InitialSectionMixin implements InitialSection {

    @Shadow
    private byte[] blockLSBArray;
    @Shadow
    private NibbleArray blockMSBArray;
    @Shadow
    private int blockRefCount;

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
    public boolean chunker$mayContain(int id) {
        // All supported block ID layouts store the low byte directly; a low-byte match falls back to the native lookup.
        if (blockLSBArray == null || blockLSBArray.length != 4096) return true;
        if (id > 255 && blockMSBArray == null) return false;
        for (byte value : blockLSBArray) {
            if (value == (byte) id) return true;
        }
        return false;
    }
}
