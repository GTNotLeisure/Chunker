package dev.chunker.mixins.early;

import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.server.ChunkAccess;

@Mixin(Chunk.class)
public abstract class TileLookupMixin {

    @Shadow
    public World worldObj;

    @Unique
    private static final ChunkPosition[][] chunker$positions = new ChunkPosition[256][];

    // Forge checks for phantom tile entities after breakBlock. An empty map cannot have one to invalidate.
    @Redirect(
        method = "func_150807_a",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/Chunk;getTileEntityUnsafe(III)Lnet/minecraft/tileentity/TileEntity;",
            ordinal = 0),
        remap = false,
        require = 0)
    private TileEntity chunker$checkRemovedBlock(Chunk chunk, int x, int y, int z) {
        if (chunk.getClass() == Chunk.class && ChunkAccess.generatingIn(worldObj) && chunk.chunkTileEntityMap.isEmpty())
            return null;
        return chunk.getTileEntityUnsafe(x, y, z);
    }

    // Cache only immutable local ChunkPosition keys during generation, leaving tile entity lookup and invalidation
    // behavior unchanged.
    @Redirect(
        method = { "getTileEntityUnsafe", "func_150806_e" },
        at = @At(value = "NEW", target = "net/minecraft/world/ChunkPosition"),
        remap = false,
        require = 0)
    private ChunkPosition chunker$localPosition(int x, int y, int z) {
        if (((x | z) & ~15) != 0 || (y & ~255) != 0 || !ChunkAccess.generatingIn(worldObj))
            return new ChunkPosition(x, y, z);
        var plane = chunker$positions[y];
        if (plane == null) chunker$positions[y] = plane = new ChunkPosition[256];
        int index = z << 4 | x;
        var position = plane[index];
        if (position == null) plane[index] = position = new ChunkPosition(x, y, z);
        return position;
    }
}
