package dev.chunker.mixins.late;

import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import dev.chunker.client.map.MinimapImages;
import xaero.common.minimap.MinimapProcessor;
import xaero.common.minimap.region.MinimapChunk;
import xaero.common.minimap.write.MinimapWriter;

@Pseudo
@Mixin(value = MinimapWriter.class, remap = false)
public abstract class XaeroMinimapMixin {

    @Shadow
    private int loadingCaving;
    @Shadow
    private int loadingLevels;

    @Inject(method = "writeTile", at = @At("RETURN"))
    private void chunker$fill(MinimapProcessor processor, double playerX, double playerY, double playerZ, World world,
        MinimapChunk chunk, MinimapChunk previous, MinimapChunk north, MinimapChunk northwest, MinimapChunk west,
        int canvasX, int canvasZ, int x, int z, boolean onlyLoad, boolean outsideRender, CallbackInfo callback) {
        MinimapImages.fill(world, chunk, x, z, loadingLevels, loadingCaving == -1);
    }
}
