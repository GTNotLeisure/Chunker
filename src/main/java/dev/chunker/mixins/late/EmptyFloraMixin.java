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

@Pseudo
@Mixin(targets = "biomesoplenty.common.world.features.WorldGenBOPFlora", remap = false)
public abstract class EmptyFloraMixin {

    @Shadow
    public Block flora;
    @Shadow
    private int groupCount;

    // BOP checks the counter before rolling offsets. Resume before any possible callback or chunk load.
    @ModifyVariable(method = "func_76484_a", at = @At("LOAD"), index = 6, require = 0)
    private int chunker$floraIndex(int index, World world, Random random, int x, int y, int z) {
        if (!getClass().equals(EmptyFloraMixin.class)) return index;
        return PlantPatch.resume(world, random, x, y, z, index, groupCount, flora);
    }
}
