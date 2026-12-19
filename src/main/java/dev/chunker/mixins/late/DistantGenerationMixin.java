package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.seibel.distanthorizons.core.level.AbstractDhServerLevel;
import com.seibel.distanthorizons.core.level.DhClientServerLevel;

@Pseudo
@Mixin(value = AbstractDhServerLevel.class, remap = false)
public abstract class DistantGenerationMixin {

    @Inject(method = "shouldDoWorldGen()Z", at = @At("HEAD"), cancellable = true, require = 1)
    private void chunker$localGeneration(CallbackInfoReturnable<Boolean> result) {
        if ((Object) this instanceof DhClientServerLevel) result.setReturnValue(false);
    }
}
