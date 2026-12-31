package dev.chunker.mixins.late;

import java.util.Random;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

import dev.chunker.integration.PlantOffsets;

@Pseudo
@Mixin(targets = "biomesoplenty.common.utils.RandomForcedPositiveOwned", remap = false)
public abstract class PlantRandomMixin implements PlantOffsets.Wrapped {

    @Shadow
    @Final
    private Random parent;

    @Override
    public Random chunker$parent() {
        return parent;
    }
}
