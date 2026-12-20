package dev.chunker.mixins.late;

import java.util.HashMap;

import net.minecraft.world.gen.feature.WorldGenerator;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import dev.chunker.server.ChunkAccess;

@Pseudo
@Mixin(targets = "biomesoplenty.api.biome.BOPBiomeDecorator", remap = false)
public abstract class BiomeWeightsMixin {

    @Inject(method = "getRandomWeightedWorldGenerator", at = @At("HEAD"), cancellable = true, require = 0)
    private static void chunker$pick(HashMap<WorldGenerator, ? extends Number> weights,
        CallbackInfoReturnable<WorldGenerator> result) {
        if (!ChunkAccess.generating()) return;
        // Match BOP's exact map traversal order, Math.random() call, and inclusive threshold check.
        double sum = 0;
        for (var value : weights.values()) sum += chunker$weight(value);
        double threshold = Math.random() * sum;
        double current = 0;
        for (var entry : weights.entrySet()) {
            current += chunker$weight(entry.getValue());
            if (current >= threshold) {
                result.setReturnValue(entry.getKey());
                return;
            }
        }
        result.setReturnValue(null);
    }

    @Unique
    private static double chunker$weight(Number value) {
        if (value instanceof Integer integer) return integer.doubleValue();
        if (value instanceof Double number) return number.isNaN() ? Double.NaN : number;
        // Parse non-integer/double numbers via toString() because widening a Float directly to double can differ from
        // its decimal value.
        return Double.parseDouble(value.toString());
    }
}
