package dev.chunker.mixins.late;

import java.util.Random;

import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;

import dev.chunker.integration.PlantOffsets;
import dev.chunker.server.ChunkAccess;
import dev.chunker.server.ChunkAccess.Batch;

@Pseudo
@Mixin(
    targets = { "biomesoplenty.common.world.features.WorldGenBOPFlora",
        "biomesoplenty.common.world.features.WorldGenBOPDoubleFlora",
        "biomesoplenty.common.world.features.WorldGenBOPLily",
        "biomesoplenty.common.world.features.WorldGenBOPUndergroundDecoration",
        "biomesoplenty.common.world.features.WorldGenBOPTallGrass",
        "biomesoplenty.common.world.features.WorldGenWaterReeds",
        "biomesoplenty.common.world.features.WorldGenBOPCoral" },
    remap = false)
public abstract class PlantScatterMixin {

    // Coral and lilies draw their metadata conditionally, after the six offset draws.
    @Redirect(
        method = "func_76484_a",
        slice = @Slice(to = @At(value = "INVOKE", target = "Ljava/util/Random;nextInt(I)I", ordinal = 5)),
        at = @At(value = "INVOKE", target = "Ljava/util/Random;nextInt(I)I"),
        require = 0)
    private int chunker$offset(Random random, int bound, @Share("offsets") LocalRef<PlantOffsets> offsets,
        @Share("pattern") LocalIntRef pattern) {
        var sequence = offsets.get();
        if (sequence != null) return sequence.next(random, bound);
        pattern.set(PlantOffsets.observe(pattern.get(), bound));
        return random.nextInt(bound);
    }

    @Redirect(
        method = "func_76484_a",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;func_147437_c(III)Z", ordinal = 0),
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

    @Inject(
        method = "func_76484_a",
        at = @At(value = "FIELD", target = "Lbiomesoplenty/common/world/features/WorldGenBOPCoral;randomMeta:Z"),
        require = 0)
    private void chunker$coral(World world, Random random, int x, int y, int z, CallbackInfoReturnable<Boolean> result,
        @Share("offsets") LocalRef<PlantOffsets> offsets, @Share("pattern") LocalIntRef pattern) {
        if (offsets.get() == null) {
            offsets.set(PlantOffsets.afterTrial(random, pattern.get(), ChunkAccess.generatingIn(world)));
        }
    }
}
