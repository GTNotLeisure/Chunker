package dev.chunker.mixins.early;

import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import org.spongepowered.asm.mixin.Dynamic;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.integration.BuriedLight;
import dev.chunker.integration.GenerationLighting;
import dev.chunker.server.ChunkAccess;

@Mixin(value = Chunk.class, priority = 1100)
public abstract class SkylightBatchMixin {

    @Shadow
    public World worldObj;

    // Keep the slice availability check before the loop and the dirty flag after it.
    @Dynamic("ArchaicFix 0.8.2 gap check")
    @ModifyVariable(
        method = "updateSkylightNeighborHeight(Lorg/embeddedt/archaicfix/lighting/world/WorldChunkSlice;IIII)V",
        at = @At(value = "STORE", ordinal = 0),
        index = 6,
        remap = false,
        require = 0)
    private int chunker$queueSky(int y, @Local(index = 2) int x, @Local(index = 3) int z, @Local(index = 5) int end) {
        return GenerationLighting.queue(worldObj, EnumSkyBlock.Sky, x, z, y, end) ? end : y;
    }

    // A mod can request a synchronous unload before the provider's next regular tick.
    @Inject(method = "onChunkUnload", at = @At("HEAD"), require = 0)
    private void chunker$flushBeforeUnload(CallbackInfo callback) {
        if (worldObj instanceof WorldServer world && ChunkAccess.generatingIn(world) && BuriedLight.supported())
            GenerationLighting.finish(world);
    }
}
