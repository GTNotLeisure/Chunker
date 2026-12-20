package dev.chunker.mixins.late;

import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.terrain.GeneratedChunk;
import dev.chunker.terrain.InitialSection;

@Pseudo
@Mixin(targets = "appeng.services.CompassService", remap = false)
public abstract class CompassScanMixin {

    // Return an empty candidate set when the chunk sections cannot contain the target block, while preserving AE2's
    // world lookup, ordering, and Future.
    @ModifyExpressionValue(
        method = "updateArea(Lnet/minecraft/world/World;III)Ljava/util/concurrent/Future;",
        at = @At(value = "INVOKE", target = "Lcom/google/common/base/Optional;asSet()Ljava/util/Set;"),
        require = 0)
    private Set<Block> chunker$candidates(Set<Block> blocks, @Local Chunk chunk, @Local(argsOnly = true) World world,
        @Local(argsOnly = true, ordinal = 1) int y) {
        if (blocks.size() != 1 || (y & ~255) != 0
            || !(chunk instanceof GeneratedChunk generated)
            || !generated.chunker$generated()
            || chunk.getClass() != Chunk.class
            || chunk.worldObj != world
            || !chunk.isChunkLoaded) return blocks;
        var target = blocks.iterator()
            .next();
        int id = Block.getIdFromBlock(target);
        if (id <= 0 || Block.getBlockById(id) != target) return blocks;
        var sections = chunk.getBlockStorageArray();
        if (sections == null || sections.length != 16) return blocks;
        int bottom = (y >> 5) << 1;
        for (int i = bottom; i < bottom + 2; i++) {
            var section = sections[i];
            if (section == null) continue;
            if (section.getClass() != ExtendedBlockStorage.class || !(section instanceof InitialSection view)
                || view.chunker$mayContain(id)) return blocks;
        }
        return Set.of();
    }
}
