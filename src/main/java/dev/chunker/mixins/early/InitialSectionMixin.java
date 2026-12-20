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
        // An extended section may already contain a high ID with a zero low byte.
        if (blockMSBArray != null || blockLSBArray == null || Blocks.stone.getTickRandomly()) return false;
        int index = y << 8 | z << 4 | x;
        if (blockLSBArray[index] != 0) return false;
        blockLSBArray[index] = 1;
        blockRefCount++;
        return true;
    }
}
