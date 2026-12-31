package dev.chunker.mixins.early;

import net.minecraft.block.Block;
import net.minecraft.world.World;
import net.minecraft.world.gen.feature.WorldGenDungeons;
import net.minecraft.world.gen.feature.WorldGenLiquids;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.server.ChunkAccess;

@Mixin({ WorldGenDungeons.class, WorldGenLiquids.class })
public abstract class FeatureReadMixin {

    // Only the lookup is shared. Every material test, liquid tick, chest and spawner uses the native generator.
    @Redirect(
        method = "generate",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;getBlock(III)Lnet/minecraft/block/Block;"),
        require = 0)
    private Block chunker$featureBlock(World world, int x, int y, int z) {
        var batch = ChunkAccess.populationBatch(world);
        return batch == null ? world.getBlock(x, y, z) : batch.block(world, x, y, z);
    }
}
