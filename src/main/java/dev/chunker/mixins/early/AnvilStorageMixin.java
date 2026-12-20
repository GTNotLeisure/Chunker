package dev.chunker.mixins.early;

import java.io.DataInputStream;
import java.io.IOException;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import dev.chunker.Chunker;
import dev.chunker.server.AnvilReadAhead;
import dev.chunker.terrain.GeneratedChunk;

@Mixin(AnvilChunkLoader.class)
public abstract class AnvilStorageMixin {

    // Allow the chunk loader to resolve pending or in-flight writes before reading from the region file stream.
    @ModifyExpressionValue(
        method = "loadChunk__Async",
        remap = false,
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/RegionFileCache;getChunkInputStream(Ljava/io/File;II)Ljava/io/DataInputStream;",
            remap = true),
        require = 0)
    private DataInputStream chunker$population(DataInputStream input, World world, int x, int z) throws IOException {
        return AnvilReadAhead.inspect((AnvilChunkLoader) (Object) this, world, x, z, input);
    }

    // Notify Chunker only after the chunk is queued for saving, since Forge fires ChunkDataEvent.Save beforehand and a
    // failed save must not publish it.
    @Inject(
        method = "saveChunk",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/AnvilChunkLoader;addChunkToPending(Lnet/minecraft/world/ChunkCoordIntPair;Lnet/minecraft/nbt/NBTTagCompound;)V",
            shift = At.Shift.AFTER),
        require = 0)
    private void chunker$queued(World world, Chunk chunk, CallbackInfo callback) {
        if (!chunk.isChunkLoaded && chunk.isTerrainPopulated
            && chunk.worldObj == world
            && chunk instanceof GeneratedChunk generated
            && generated.chunker$generated()
            && Chunker.instance != null) Chunker.instance.queued(chunk);
    }
}
