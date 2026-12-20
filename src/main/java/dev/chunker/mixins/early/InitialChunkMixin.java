package dev.chunker.mixins.early;

import net.minecraft.block.Block;
import net.minecraft.block.BlockStone;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;

import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.GeneratedChunk;
import dev.chunker.terrain.InitialSection;

@Mixin(Chunk.class)
public abstract class InitialChunkMixin implements GeneratedChunk {

    @Unique
    private boolean chunker$generated;

    @Override
    public boolean chunker$generated() {
        return chunker$generated;
    }

    @WrapWithCondition(
        method = "<init>(Lnet/minecraft/world/World;[Lnet/minecraft/block/Block;[BII)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;func_150818_a(IIILnet/minecraft/block/Block;)V",
            remap = false),
        require = 0)
    private boolean chunker$initialize(ExtendedBlockStorage section, int x, int y, int z, Block block,
        @Local(argsOnly = true) World world, @Share("stone") LocalIntRef mode) {
        if (block != Blocks.stone) return true;
        // Validate block IDs once per chunk construction; block metadata still uses the original setter.
        if (mode.get() == 0) {
            boolean supported = ChunkAccess.generatingIn(world) && getClass().equals(Chunk.class)
                && block.getClass() == BlockStone.class
                && Block.getBlockById(0) == Blocks.air
                && Block.getBlockById(1) == block
                && Block.getIdFromBlock(block) == 1;
            chunker$generated = supported;
            mode.set(supported ? 1 : -1);
        }
        return mode.get() < 0 || section.getClass() != ExtendedBlockStorage.class
            || !(section instanceof InitialSection fresh)
            || !fresh.chunker$placeStone(x, y, z);
    }
}
