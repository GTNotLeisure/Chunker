package dev.chunker.mixins.late;

import net.minecraft.world.IBlockAccess;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import dev.chunker.client.map.MapBlockAccess;
import journeymap.client.forge.helper.impl.ForgeHelper_1_7_10;

@Pseudo
@Mixin(value = ForgeHelper_1_7_10.class, remap = false)
public abstract class JourneyMapColorMixin {

    @Inject(method = "getIBlockAccess", at = @At("HEAD"), cancellable = true, require = 0)
    private void chunker$surfaceColors(CallbackInfoReturnable<IBlockAccess> result) {
        var access = MapBlockAccess.current();
        if (access != null) result.setReturnValue(access);
    }
}
