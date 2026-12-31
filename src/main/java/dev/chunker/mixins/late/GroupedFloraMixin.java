package dev.chunker.mixins.late;

import java.util.Random;

import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import dev.chunker.integration.PlantPatch;

@Pseudo
@Mixin(
    targets = { "biomesoplenty.common.world.features.WorldGenBOPDoubleFlora",
        "biomesoplenty.common.world.features.WorldGenBOPLily" },
    remap = false)
public abstract class GroupedFloraMixin {

    @Shadow(remap = false)
    private int groupCount;

    // Double plants and lilies have distinct placement rules. Only reject occupied targets.
    @ModifyVariable(method = "func_76484_a", at = @At("LOAD"), index = 6, require = 0)
    private int chunker$groupIndex(int index, World world, Random random, int x, int y, int z) {
        return PlantPatch.resume(world, random, x, y, z, index, groupCount, null);
    }
}
