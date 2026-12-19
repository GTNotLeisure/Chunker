package dev.chunker.mixins.late;

import net.minecraft.client.multiplayer.WorldClient;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.seibel.distanthorizons.core.level.IServerKeyedClientLevel;
import com.seibel.distanthorizons.core.world.DhClientWorld;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;

import dev.chunker.client.ClientWorldIdentity;

@Pseudo
@Mixin(value = DhClientWorld.class, remap = false)
public abstract class DistantWorldMixin {

    @Inject(method = "ensureLevelKeyWhenAvailable", at = @At("RETURN"), cancellable = true, require = 1)
    private void chunker$waitForIdentity(IClientLevelWrapper wrapper, CallbackInfoReturnable<Boolean> result) {
        if (result.getReturnValueZ() && !(wrapper instanceof IServerKeyedClientLevel)
            && wrapper.getWrappedMcObject() instanceof WorldClient world
            && ClientWorldIdentity.pending(world)) result.setReturnValue(false);
    }
}
