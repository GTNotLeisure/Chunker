package dev.chunker.mixins.early;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.block.BlockAir;
import net.minecraft.block.BlockFlower;
import net.minecraft.block.BlockMushroom;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.gen.feature.WorldGenFlowers;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import dev.chunker.integration.PlantOffsets;
import dev.chunker.integration.PlantPatch;
import dev.chunker.server.ChunkAccess;

@Mixin(WorldGenFlowers.class)
public abstract class EmptyFlowersMixin {

    @Shadow(remap = false)
    private Block field_150552_a;

    @ModifyVariable(method = "generate", at = @At("LOAD"), index = 6, require = 0)
    private int chunker$flowerIndex(int index, World world, Random random, int x, int y, int z) {
        return getClass().equals(WorldGenFlowers.class)
            ? PlantPatch.resume(world, random, x, y, z, index, 64, field_150552_a)
            : index;
    }

    @Inject(method = "generate", at = @At("HEAD"), cancellable = true, require = 0)
    private void chunker$empty(World world, Random random, int x, int y, int z,
        CallbackInfoReturnable<Boolean> result) {
        if (!getClass().equals(WorldGenFlowers.class) || field_150552_a == null) return;
        var type = field_150552_a.getClass();
        if (type != BlockFlower.class && type != BlockMushroom.class) return;
        var batch = ChunkAccess.populationBatch(world);
        if (batch != null && Blocks.air.getClass() == BlockAir.class
            && batch.emptyScatter(world, x, y, z)
            && PlantOffsets.advanceEmpty(random, 64)) result.setReturnValue(true);
    }
}
