package dev.chunker.mixins.late;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.integration.StoneLookup;
import dev.chunker.server.ChunkAccess;

@Pseudo
@Mixin(targets = "gregtech.api.enums.StoneType", remap = false)
public abstract class StoneTypeMixin {

    @Unique
    private static final String chunker$find = "findStoneType(Lnet/minecraft/world/World;III)Lgregtech/api/enums/StoneType;";
    @Unique
    private static final String chunker$types = "Lgregtech/api/enums/StoneType;STONE_TYPES:Ljava/util/List;";

    @Redirect(
        method = chunker$find,
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;func_147439_a(III)Lnet/minecraft/block/Block;"),
        require = 0)
    private static Block chunker$block(World world, int x, int y, int z) {
        var batch = ChunkAccess.populationBatch(world);
        return batch == null ? world.getBlock(x, y, z) : batch.block(world, x, y, z);
    }

    @Redirect(
        method = chunker$find,
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;func_72805_g(III)I"),
        require = 0)
    private static int chunker$metadata(World world, int x, int y, int z) {
        var batch = ChunkAccess.populationBatch(world);
        return batch == null ? world.getBlockMetadata(x, y, z) : batch.metadata(world, x, y, z);
    }

    // The list size is read after the air check and both world reads. Keep those reads on every call.
    @Inject(
        method = chunker$find,
        at = @At(value = "FIELD", target = chunker$types, ordinal = 0),
        cancellable = true,
        require = 0)
    private static void chunker$lookup(World world, int x, int y, int z, CallbackInfoReturnable<Object> result,
        @Local Block block, @Local(index = 5) int metadata) {
        var lookup = StoneLookup.current(world);
        if (lookup == null) return;
        var match = lookup.find(block, metadata);
        if (match != null) result.setReturnValue(match.type());
    }

    @Inject(
        method = chunker$find,
        at = @At("RETURN"),
        slice = @Slice(from = @At(value = "FIELD", target = chunker$types, ordinal = 0)),
        require = 0)
    private static void chunker$remember(World world, int x, int y, int z, CallbackInfoReturnable<Object> result,
        @Local Block block, @Local(index = 5) int metadata) {
        var lookup = StoneLookup.current(world);
        if (lookup != null) lookup.remember(block, metadata, result.getReturnValue());
    }
}
