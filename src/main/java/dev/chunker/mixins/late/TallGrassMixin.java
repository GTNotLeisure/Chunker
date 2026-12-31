package dev.chunker.mixins.late;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import dev.chunker.integration.PlantPatch;
import dev.chunker.server.ChunkAccess;

@Pseudo
@Mixin(
    targets = { "biomesoplenty.common.world.features.WorldGenBOPTallGrass",
        "biomesoplenty.common.world.features.WorldGenBOPUndergroundDecoration" },
    remap = false)
public abstract class TallGrassMixin {

    @Shadow(remap = false)
    private Block tallGrass;

    // Both decorators use the height left by the descent and the same 128-attempt patch.
    @ModifyVariable(method = "func_76484_a", at = @At("LOAD"), index = 7, require = 0)
    private int chunker$grassIndex(int index, World world, Random random, int x, int y, int z) {
        return PlantPatch.resume(world, random, x, y, z, index, 128, tallGrass);
    }

    @ModifyVariable(method = "func_76484_a", at = @At("HEAD"), argsOnly = true, ordinal = 1, require = 0)
    private int chunker$grassStart(int height, World world, Random random, int x, int y, int z) {
        var batch = ChunkAccess.populationBatch(world);
        return batch == null ? height : batch.grassStart(world, x, height, z);
    }
}
