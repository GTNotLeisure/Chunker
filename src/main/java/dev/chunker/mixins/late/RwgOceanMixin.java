package dev.chunker.mixins.late;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import cpw.mods.fml.common.registry.GameRegistry;
import dev.chunker.server.ChunkAccess;
import rwg2.biomes.realistic.ocean.RealisticBiomeBOPOcean;

@Mixin(value = RealisticBiomeBOPOcean.class, remap = false)
public abstract class RwgOceanMixin {

    @Unique
    private Block chunker$coral;
    @Unique
    private Block chunker$fan;

    // RWG checks Y 1 through 62 in order. Keep the original loop from the first candidate,
    // including the kelp height jump and all changes made by coral callbacks.
    @ModifyVariable(method = "sanitizeColumn", at = @At(value = "STORE", ordinal = 0), index = 4, require = 0)
    private int chunker$coralStart(int start, World world, int x, int z) {
        var batch = ChunkAccess.populationBatch(world);
        if (start != 1 || batch == null) return start;
        if (chunker$coral == null) chunker$coral = GameRegistry.findBlock("BiomesOPlenty", "coral1");
        if (chunker$fan == null) chunker$fan = GameRegistry.findBlock("BiomesOPlenty", "coral2");
        return batch.firstInColumn(x, z, start, 63, chunker$coral, chunker$fan);
    }
}
