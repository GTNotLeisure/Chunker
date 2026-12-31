package dev.chunker.mixins.late;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;

import dev.chunker.integration.PlantPatch;
import dev.chunker.server.ChunkAccess;

@Pseudo
@Mixin(targets = "biomesoplenty.common.world.features.WorldGenWaterReeds", remap = false)
public abstract class WaterReedsMixin {

    @ModifyVariable(method = "func_76484_a", at = @At("LOAD"), index = 6, require = 0)
    private int chunker$reedIndex(int index, World world, Random random, int x, int y, int z,
        @Share("plant") LocalRef<Block> plant) {
        return PlantPatch.reeds(world, random, x, y, z, index, plant.get());
    }

    // BOP passes BOPCBlocks.plants with damage 14 to its read-only placement check.
    // Keep one probe per invocation so nested generation never shares a mutable stack with its caller.
    @WrapOperation(
        method = "func_76484_a",
        at = @At(value = "NEW", target = "(Lnet/minecraft/block/Block;II)Lnet/minecraft/item/ItemStack;"),
        require = 0)
    private ItemStack chunker$probe(Block block, int count, int metadata, Operation<ItemStack> create,
        @Local(argsOnly = true) World world, @Share("plant") LocalRef<Block> plant,
        @Share("probe") LocalRef<ItemStack> probe) {
        if (count != 1 || metadata != 14) return create.call(block, count, metadata);
        if (block == plant.get() && probe.get() != null) return probe.get();
        var stack = create.call(block, count, metadata);
        if (ChunkAccess.generatingIn(world) && block != null
            && "biomesoplenty.common.blocks.BlockBOPPlant".equals(
                block.getClass()
                    .getName())) {
            plant.set(block);
            probe.set(stack);
        }
        return stack;
    }
}
