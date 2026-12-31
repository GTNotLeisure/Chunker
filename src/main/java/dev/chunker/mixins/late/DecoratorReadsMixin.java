package dev.chunker.mixins.late;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;

import dev.chunker.server.ChunkAccess;
import dev.chunker.server.ChunkAccess.Batch;

@Pseudo
@Mixin(
    targets = { "biomesoplenty.common.world.features.WorldGenWaterside",
        "biomesoplenty.common.world.features.WorldGenBOPCoral",
        "biomesoplenty.common.world.features.WorldGenBOPTallGrass",
        "biomesoplenty.common.world.features.WorldGenBOPUndergroundDecoration",
        "biomesoplenty.common.world.features.WorldGenWaterReeds" },
    remap = false)
public abstract class DecoratorReadsMixin {

    // These decorators revisit the same few chunks in their inner loops. Only reuse the lookup
    // context for this invocation. Each read sees all intervening placements and callback writes.
    @Redirect(
        method = "func_76484_a",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;func_147439_a(III)Lnet/minecraft/block/Block;"),
        require = 0)
    private Block chunker$read(World world, int x, int y, int z, @Share("reads") LocalRef<Batch> reads) {
        var batch = reads.get();
        if (batch == null) {
            batch = ChunkAccess.populationBatch(world);
            if (batch == null) return world.getBlock(x, y, z);
            reads.set(batch);
        }
        return batch.block(world, x, y, z);
    }
}
