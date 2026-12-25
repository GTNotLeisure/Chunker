package dev.chunker.mixins.late;

import net.minecraft.world.IBlockAccess;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import WayFarMap.client.map.BlockColors;
import dev.chunker.client.map.WayfarerImages;

@Pseudo
@Mixin(value = BlockColors.class, remap = false)
public abstract class WayfarerColorMixin {

    @ModifyVariable(method = "getColor", at = @At("HEAD"), argsOnly = true, index = 0, require = 0)
    private static IBlockAccess chunker$surfaceColors(IBlockAccess original) {
        return WayfarerImages.colors(original);
    }
}
