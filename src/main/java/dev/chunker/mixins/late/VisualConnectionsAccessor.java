package dev.chunker.mixins.late;

import net.minecraft.block.Block;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Invoker;

@Pseudo
@Mixin(targets = "net.rasanovum.roxy.legacy.bridge.VisualConnections", remap = false)
public interface VisualConnectionsAccessor {

    @Invoker("handles")
    static boolean chunker$handles(Block block) {
        throw new AssertionError();
    }
}
