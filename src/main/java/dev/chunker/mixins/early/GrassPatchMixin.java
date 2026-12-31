package dev.chunker.mixins.early;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.world.World;
import net.minecraft.world.gen.feature.WorldGenTallGrass;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import dev.chunker.integration.PlantPatch;

@Mixin(WorldGenTallGrass.class)
public abstract class GrassPatchMixin {

    @Shadow(remap = false)
    private Block field_150522_a;

    // The height argument now contains the result of the native air and leaf descent.
    @ModifyVariable(method = "generate", at = @At("LOAD"), index = 7, require = 0)
    private int chunker$vanillaGrass(int index, World world, Random random, int x, int y, int z) {
        return getClass().equals(WorldGenTallGrass.class)
            ? PlantPatch.resume(world, random, x, y, z, index, 128, field_150522_a)
            : index;
    }
}
