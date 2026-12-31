package dev.chunker.mixins.late;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;

import dev.chunker.integration.RandomSeed;
import dev.chunker.server.ChunkAccess;
import dev.chunker.server.ChunkAccess.Batch;

@Pseudo
@Mixin(targets = "biomesoplenty.common.world.features.WorldGenSplotches", remap = false)
public abstract class SplotchesMixin {

    @Shadow(remap = false)
    private int numberOfBlocks;

    @Inject(
        method = "func_76484_a",
        slice = @Slice(
            from = @At(value = "INVOKE", target = "Ljava/util/Random;nextInt(I)I", ordinal = 1),
            to = @At(value = "INVOKE", target = "Ljava/util/Random;nextDouble()D")),
        at = @At(value = "CONSTANT", args = "intValue=0", ordinal = 0),
        locals = LocalCapture.CAPTURE_FAILSOFT,
        cancellable = true,
        require = 0)
    private void chunker$emptySplotch(World world, Random random, int x, int y, int z,
        CallbackInfoReturnable<Boolean> result, float angle, double startX, double endX, double startZ, double endZ,
        double startY, double endY) {
        int size = numberOfBlocks;
        if (size < 8 || size > 64 || y < 0 || y > 255) return;
        var batch = ChunkAccess.populationBatch(world);
        if (batch == null || !RandomSeed.standardDoubles(random)) return;
        // The maximum radius is size / 16 + 0.5. Round outward and include both endpoints.
        int margin = (size + 23) >> 4;
        if (!batch.emptyVolume(
            world,
            (int) Math.floor(Math.min(startX, endX)) - margin,
            (int) Math.min(startY, endY) - margin,
            (int) Math.floor(Math.min(startZ, endZ)) - margin,
            (int) Math.floor(Math.max(startX, endX)) + margin,
            (int) Math.max(startY, endY) + margin,
            (int) Math.floor(Math.max(startZ, endZ)) + margin)) return;
        // BOP delegates nextInt to its parent but nextDouble advances the wrapper itself.
        for (int step = 0; step <= size; step++) random.nextDouble();
        result.setReturnValue(true);
    }

    // The air check and the list membership check use the same position with no intervening callbacks.
    // Retain just this pair of reads. A provider miss must still perform both native lookups.
    @Redirect(
        method = "func_76484_a",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/World;func_147439_a(III)Lnet/minecraft/block/Block;",
            ordinal = 0),
        require = 0)
    private Block chunker$splotches(World world, int x, int y, int z, @Share("reads") LocalRef<Batch> reads,
        @Share("checkedBlock") LocalRef<Block> checked) {
        var batch = reads.get();
        if (batch == null) {
            batch = ChunkAccess.populationBatch(world);
            if (batch == null) return world.getBlock(x, y, z);
            reads.set(batch);
        }
        var block = batch.loadedBlock(world, x, y, z);
        checked.set(block);
        return block == null ? world.getBlock(x, y, z) : block;
    }

    @Redirect(
        method = "func_76484_a",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/World;func_147439_a(III)Lnet/minecraft/block/Block;",
            ordinal = 1),
        require = 0)
    private Block chunker$membership(World world, int x, int y, int z, @Share("checkedBlock") LocalRef<Block> checked) {
        var block = checked.get();
        return block == null ? world.getBlock(x, y, z) : block;
    }
}
