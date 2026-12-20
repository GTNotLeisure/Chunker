package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelPromise;

@Pseudo
@Mixin(targets = "cn.ussshenzhou.notenoughbandwidth.pipeline.PacketAggregator", remap = false)
public abstract class PacketAggregatorMixin {

    @Redirect(
        method = "userEventTriggered",
        at = @At(value = "INVOKE", target = "Lio/netty/channel/ChannelPromise;cancel(Z)Z"),
        require = 0)
    private boolean chunker$cancelOldPeerWrite(ChannelPromise promise, boolean interrupt) {
        // Remove the exception-forwarding listener before cancelling so FML does not treat a cancelled write as a
        // network I/O failure.
        promise.removeListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
        return promise.cancel(interrupt);
    }
}
