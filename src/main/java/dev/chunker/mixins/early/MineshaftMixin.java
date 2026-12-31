package dev.chunker.mixins.early;

import net.minecraft.world.gen.structure.MapGenMineshaft;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import dev.chunker.terrain.MapCandidates;

@Mixin(MapGenMineshaft.class)
public abstract class MineshaftMixin implements MapCandidates.Mineshaft {

    @Shadow(remap = false)
    private double field_82673_e;

    @Override
    public double chunker$chance() {
        return field_82673_e;
    }
}
