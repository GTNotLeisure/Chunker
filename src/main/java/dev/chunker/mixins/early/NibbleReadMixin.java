package dev.chunker.mixins.early;

import net.minecraft.world.chunk.NibbleArray;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import dev.chunker.terrain.PackedNibbles;

@Mixin(NibbleArray.class)
public abstract class NibbleReadMixin implements PackedNibbles {

    @Shadow
    @Final
    public byte[] data;
    @Shadow
    @Final
    private int depthBits;
    @Shadow
    @Final
    private int depthBitsPlusFour;

    @Override
    public boolean chunker$sectionLayout() {
        return depthBits == 4 && depthBitsPlusFour == 8 && data != null && data.length == 2048;
    }

    /**
     * @author Chunker
     * @reason Keep the complete vanilla index for all depths and select the nibble with a variable shift.
     *         Lighting, metadata and extended IDs all read these packed values in irregular order.
     */
    @Overwrite
    public int get(int x, int y, int z) {
        int index = y << depthBitsPlusFour | z << depthBits | x;
        return data[index >> 1] >>> ((index & 1) << 2) & 15;
    }

    /**
     * @author Chunker
     * @reason Select the half byte without a branch for irregular light and metadata updates.
     */
    @Overwrite
    public void set(int x, int y, int z, int value) {
        int index = y << depthBitsPlusFour | z << depthBits | x;
        int shift = (index & 1) << 2;
        int slot = index >> 1;
        data[slot] = (byte) (data[slot] & ~(15 << shift) | (value & 15) << shift);
    }
}
