package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Invoker;

@Pseudo
@Mixin(targets = "net.rasanovum.roxy.legacy.bridge.LegacyModelInputs", remap = false)
public interface LegacyModelsAccessor {

    @Invoker("captureCached")
    static void chunker$capture(String name, int meta) throws Exception {
        throw new AssertionError();
    }

    @Invoker("needsNewBake")
    static boolean chunker$rebake(String name, int meta) {
        throw new AssertionError();
    }
}
