package dev.chunker.mixins.late;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.client.map.MapWakeup;
import xaero.map.MapProcessor;

@Pseudo
@Mixin(value = MapProcessor.class, remap = false)
public abstract class XaeroMapProcessorMixin implements MapWakeup {

    @Unique
    private final Semaphore chunker$reads = new Semaphore(0);

    @Override
    public void chunker$wakeReader() {
        // One signal is sufficient even when multiple requests arrive before the reader next waits.
        if (chunker$reads.availablePermits() == 0) chunker$reads.release();
    }

    @Redirect(method = "run", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;sleep(J)V"), require = 0)
    private void chunker$waitForReads(long millis) throws InterruptedException {
        chunker$reads.tryAcquire(millis, TimeUnit.MILLISECONDS);
    }
}
