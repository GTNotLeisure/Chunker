package dev.chunker.mixins.late;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.GeneratedChunk;
import dev.chunker.terrain.InitialSection;

@Pseudo
@Mixin(targets = "ganymedes01.etfuturum.world.EtFuturumLateWorldGenerator", remap = false)
public abstract class CoarseDirtMixin {

    @Inject(method = "doCoarseDirtGen", at = @At("HEAD"), cancellable = true, require = 0)
    private void chunker$checkDirt(Chunk chunk, CallbackInfo callback) {
        if (chunk.getClass() != Chunk.class || !chunk.isChunkLoaded
            || !ChunkAccess.generatingIn(chunk.worldObj)
            || !(chunk instanceof GeneratedChunk generated)
            || !generated.chunker$generated()) return;
        var sections = chunk.getBlockStorageArray();
        int dirt = Block.getIdFromBlock(Blocks.dirt);
        if (sections == null || sections.length != 16 || dirt <= 0 || Block.getBlockById(dirt) != Blocks.dirt) return;

        // This pass only replaces dirt:1 in the current chunk. Check all sections, even above the height map.
        // Never reuse the result across callbacks that could have placed more dirt.
        for (var section : sections) {
            if (section == null) continue;
            if (section.getClass() != ExtendedBlockStorage.class || !(section instanceof InitialSection view)
                || view.chunker$mayContain(dirt, 1)) return;
        }
        callback.cancel();
    }
}
