package dev.chunker.mixins.late;

import java.util.Random;

import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;

import dev.chunker.integration.PlantOffsets;
import dev.chunker.server.ChunkAccess;
import rwg2.deco.DecoGrass;
import rwg2.deco.DecoWaterGrass;

@Mixin(value = { DecoGrass.class, DecoWaterGrass.class }, remap = false)
public abstract class RwgGrassMixin {

    @ModifyVariable(method = "func_76484_a", at = @At("HEAD"), argsOnly = true, ordinal = 1, require = 0)
    private int chunker$grassStart(int height, World world, Random random, int x, int y, int z) {
        // Water grass can return early below its minimum height, even in a missing section.
        if (!getClass().equals(DecoGrass.class)) return height;
        var batch = ChunkAccess.populationBatch(world);
        return batch == null ? height : batch.grassStart(world, x, height, z);
    }

    // Each of the three mutually exclusive loops draws all six offsets before any world access.
    // Bind on the first draw so callbacks during the descent retain the original RNG.
    @Redirect(
        method = "func_76484_a",
        at = @At(value = "INVOKE", target = "Ljava/util/Random;nextInt(I)I"),
        require = 0)
    private int chunker$offset(Random random, int bound, World world, Random source, int x, int y, int z,
        @Share("offsets") LocalRef<PlantOffsets> offsets) {
        var sequence = offsets.get();
        if (sequence == null) {
            if (random != source || !ChunkAccess.generatingIn(world)) return random.nextInt(bound);
            sequence = PlantOffsets.bind(random);
            offsets.set(sequence);
        }
        return sequence.next(random, bound);
    }
}
