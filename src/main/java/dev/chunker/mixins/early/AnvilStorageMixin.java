package dev.chunker.mixins.early;

import java.io.DataInputStream;
import java.io.File;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.Chunker;
import dev.chunker.server.AnvilInput;
import dev.chunker.terrain.GeneratedChunk;
import dev.chunker.worldgen.GenerationRuntime;

@Mixin(AnvilChunkLoader.class)
public abstract class AnvilStorageMixin {

    // Stop only an explicit queue lookup. The normal pending and in-flight checks run first.
    @Inject(
        method = "chunkExists",
        remap = false,
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/RegionFileCache;createOrLoadRegionFile(Ljava/io/File;II)Lnet/minecraft/world/chunk/storage/RegionFile;",
            remap = true),
        cancellable = true,
        require = 0)
    private void chunker$queue(World world, int x, int z, CallbackInfoReturnable<Boolean> result) {
        if (AnvilInput.stopAtDisk((AnvilChunkLoader) (Object) this, world, x, z)) result.setReturnValue(false);
    }

    @WrapOperation(
        method = "loadChunk__Async",
        remap = false,
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/RegionFileCache;getChunkInputStream(Ljava/io/File;II)Ljava/io/DataInputStream;",
            remap = true),
        require = 0)
    private DataInputStream chunker$input(File directory, int x, int z, Operation<DataInputStream> original,
        @Local(argsOnly = true) World world) {
        var stream = AnvilInput.stream((AnvilChunkLoader) (Object) this, world, x, z);
        return stream != null ? stream : original.call(directory, x, z);
    }

    // Forge stage two runs before ChunkDataEvent.Load and live publication. A stage-one
    // preflight or a map-only read never reaches this method.
    @Inject(method = "loadEntities", remap = false, at = @At("HEAD"), require = 0)
    private void chunker$restore(World world, NBTTagCompound level, Chunk chunk, CallbackInfo callback) {
        if (chunk == null || chunk.worldObj != world) return;
        GenerationRuntime.restore((AnvilChunkLoader) (Object) this, chunk);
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
