package dev.chunker.mixins.late;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.server.ChunkAccess;

@Pseudo
@Mixin(
    targets = { "biomesoplenty.common.blocks.templates.BOPBlockWorldDecor", "biomesoplenty.common.blocks.BlockBOPPlant",
        "biomesoplenty.common.blocks.BlockBOPFoliage", "biomesoplenty.common.blocks.BlockBOPFlower",
        "biomesoplenty.common.blocks.BlockBOPFlower2" },
    remap = false)
public abstract class PlantSupportMixin {

    @Redirect(
        method = { "func_149705_a", "isValidPosition" },
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;func_147439_a(III)Lnet/minecraft/block/Block;"),
        require = 0)
    private Block chunker$support(World world, int x, int y, int z) {
        var batch = ChunkAccess.populationBatch(world);
        return batch == null ? world.getBlock(x, y, z) : batch.block(world, x, y, z);
    }
}
