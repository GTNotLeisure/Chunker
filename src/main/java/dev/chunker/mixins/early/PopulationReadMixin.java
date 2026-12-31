package dev.chunker.mixins.early;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.server.ChunkAccess;

@Mixin(World.class)
public abstract class PopulationReadMixin {

    // Keep neighbor notification reads untouched. Portal mods attach side effects to that call site.
    @Redirect(
        method = "isAirBlock",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;getBlock(III)Lnet/minecraft/block/Block;"),
        require = 0)
    private Block chunker$populationRead(World world, int x, int y, int z) {
        var batch = ChunkAccess.populationBatch(world);
        return batch == null ? world.getBlock(x, y, z) : batch.block(world, x, y, z);
    }
}
