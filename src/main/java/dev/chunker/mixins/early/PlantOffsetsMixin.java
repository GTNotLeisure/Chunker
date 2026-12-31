package dev.chunker.mixins.early;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.block.BlockAir;
import net.minecraft.block.BlockMushroom;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.gen.feature.WorldGenFlowers;
import net.minecraft.world.gen.feature.WorldGenTallGrass;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;

import dev.chunker.integration.PlantOffsets;
import dev.chunker.server.ChunkAccess;
import dev.chunker.server.ChunkAccess.Batch;

@Mixin({ WorldGenFlowers.class, WorldGenTallGrass.class })
public abstract class PlantOffsetsMixin {

    @ModifyVariable(method = "generate", at = @At("HEAD"), argsOnly = true, ordinal = 1, require = 0)
    private int chunker$grassStart(int height, World world, Random random, int x, int y, int z) {
        if (!getClass().equals(WorldGenTallGrass.class)) return height;
        var batch = ChunkAccess.populationBatch(world);
        return batch == null ? height : batch.grassStart(world, x, height, z);
    }

    // Ordinary air cannot support a vanilla mushroom. Reject only that case before the light read
    // drains pending updates. Other substrates retain the native mycelium, podzol and Forge checks.
    @Redirect(
        method = "generate",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/block/Block;canBlockStay(Lnet/minecraft/world/World;III)Z"),
        require = 0)
    private boolean chunker$canStay(Block plant, World world, int x, int y, int z,
        @Share("batch") LocalRef<Batch> batch) {
        var reads = batch.get();
        if (reads != null && (plant == Blocks.brown_mushroom || plant == Blocks.red_mushroom)
            && plant.getClass() == BlockMushroom.class
            && y > 0
            && y < 256
            && Blocks.air.getClass() == BlockAir.class
            && reads.block(world, x, y - 1, z) == Blocks.air) return false;
        return plant.canBlockStay(world, x, y, z);
    }

    @Redirect(
        method = "generate",
        at = @At(value = "INVOKE", target = "Ljava/util/Random;nextInt(I)I", remap = false),
        require = 0)
    private int chunker$offset(Random random, int bound, @Share("offsets") LocalRef<PlantOffsets> offsets,
        @Share("pattern") LocalIntRef pattern) {
        var sequence = offsets.get();
        if (sequence != null) return sequence.next(random, bound);
        pattern.set(PlantOffsets.observe(pattern.get(), bound));
        return random.nextInt(bound);
    }

    // Check one complete iteration before reserving any draws. A missing hook or changed sequence stays native.
    @Redirect(
        method = "generate",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;isAirBlock(III)Z", ordinal = 0),
        require = 0)
    private boolean chunker$air(World world, int x, int y, int z, World source, Random random, int originX, int originY,
        int originZ, @Share("offsets") LocalRef<PlantOffsets> offsets, @Share("pattern") LocalIntRef pattern,
        @Share("batch") LocalRef<Batch> batch) {
        if (offsets.get() == null) {
            offsets.set(
                PlantOffsets.afterTrial(random, pattern.get(), source == world && ChunkAccess.generatingIn(world)));
            if (source == world) batch.set(ChunkAccess.populationBatch(world));
        }
        var reads = batch.get();
        return reads == null ? world.isAirBlock(x, y, z)
            : reads.block(world, x, y, z)
                .isAir(world, x, y, z);
    }
}
