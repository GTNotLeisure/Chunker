package dev.chunker.mixins.early;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.integration.BuriedLight;
import dev.chunker.integration.GenerationLighting;
import dev.chunker.server.ChunkAccess;

@Mixin(World.class)
public abstract class BuriedBlockMixin {

    // Keep the complete Forge placement path, including all callbacks and notifications.
    @Redirect(
        method = "setBlock(IIILnet/minecraft/block/Block;II)Z",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;func_147451_t(III)Z", remap = false),
        require = 0)
    private boolean chunker$checkBuried(World world, int x, int y, int z, int targetX, int targetY, int targetZ,
        Block block, int metadata, int flags) {
        var batch = ChunkAccess.populationBatch(world);
        if (batch != null && BuriedLight.supported()
            && x == targetX
            && y == targetY
            && z == targetZ
            && !world.captureBlockSnapshots
            && !world.restoringBlockSnapshots) {
            if (flags == 2 && (block == Blocks.dirt || block == Blocks.gravel) && batch.settled(world, x, y, z, block))
                return true;
            if (GenerationLighting.queuePair(world, x, y, z)) return true;
        }
        return world.func_147451_t(x, y, z);
    }
}
