package dev.chunker.mixins.late;

import net.minecraft.block.Block;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Invoker;

@Pseudo
@Mixin(targets = "net.rasanovum.roxy.legacy.bridge.ConnectedTextures", remap = false)
public interface ConnectedTexturesAccessor {

    @Invoker("applies")
    static boolean chunker$applies(Block block, int meta) {
        throw new AssertionError();
    }
}
