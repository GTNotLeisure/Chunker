package dev.chunker.mixins.late;

import net.minecraft.block.BlockAir;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import dev.chunker.server.ChunkAccess;

@Pseudo
@Mixin(targets = "biomesoplenty.common.blocks.BlockBOPPlant", remap = false)
public abstract class PlantLightMixin {

    @Shadow
    public abstract boolean isValidPosition(World world, int x, int y, int z, int metadata);

    // BOP handles hanging plants and the light-independent variants before this call. For the
    // remaining variants an exposed sky already satisfies the light test, even at night.
    @Inject(
        method = "func_149705_a",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;func_72883_k(III)I"),
        cancellable = true,
        locals = LocalCapture.CAPTURE_FAILSOFT,
        require = 0)
    private void chunker$checkSupport(World world, int x, int y, int z, int side, ItemStack stack,
        CallbackInfoReturnable<Boolean> result, int metadata) {
        var batch = ChunkAccess.populationBatch(world);
        if (batch == null || (y & ~255) != 0 || !getClass().equals(PlantLightMixin.class)) return;
        var below = batch.block(world, x, y - 1, z);
        if (below == Blocks.air && below.getClass() == BlockAir.class || metadata == 14 && below != Blocks.water) {
            result.setReturnValue(false);
        } else if (world.canBlockSeeTheSky(x, y, z)) {
            result.setReturnValue(isValidPosition(world, x, y, z, metadata));
        }
    }
}
