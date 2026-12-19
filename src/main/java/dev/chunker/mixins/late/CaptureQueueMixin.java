package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import dev.chunker.client.RoxyCapture;

@Pseudo
@Mixin(targets = "net.rasanovum.roxy.legacy.terrain.CaptureQueue", remap = false)
public abstract class CaptureQueueMixin {

    @Shadow
    public abstract int size();

    @Inject(method = { "offer", "clear" }, at = @At("RETURN"))
    private void chunker$queued(CallbackInfo info) {
        RoxyCapture.pressure(size());
    }

    @Inject(method = "poll", at = @At("RETURN"))
    private void chunker$drained(CallbackInfoReturnable<?> info) {
        RoxyCapture.pressure(size());
    }
}
