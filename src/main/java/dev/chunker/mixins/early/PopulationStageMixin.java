package dev.chunker.mixins.early;

import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.ChunkProviderServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.server.ChunkAccess;
import dev.chunker.worldgen.GenerationRuntime;

@Mixin(ChunkProviderServer.class)
public abstract class PopulationStageMixin {

    @WrapMethod(method = "populate", require = 0)
    private void chunker$region(IChunkProvider source, int x, int z, Operation<Void> original) {
        var provider = (ChunkProviderServer) (Object) this;
        var world = provider.worldObj;
        var batch = ChunkAccess.populationBatch(world);
        if (batch == null || provider != world.theChunkProviderServer || provider != world.getChunkProvider()) {
            original.call(source, x, z);
            return;
        }
        batch.populate(x, z, () -> original.call(source, x, z));
    }

    // Inside the unpopulated branch, after provider lookup and before the first light and population callbacks.
    @Inject(
        method = "populate",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/chunk/Chunk;func_150809_p()V", remap = false),
        require = 0)
    private void chunker$features(IChunkProvider source, int x, int z, CallbackInfo callback, @Local Chunk target) {
        GenerationRuntime.populate((ChunkProviderServer) (Object) this, target, x, z);
    }
}
