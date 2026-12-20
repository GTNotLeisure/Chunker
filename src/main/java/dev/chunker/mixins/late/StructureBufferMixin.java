package dev.chunker.mixins.late;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;

import dev.chunker.server.ChunkAccess;

@Pseudo
@Mixin(
    targets = { "astrotibs.villagenames.igloo.IglooGeneratorIWG",
        "astrotibs.villagenames.prismarine.monument.MonumentGeneratorIWG" },
    remap = false)
public abstract class StructureBufferMixin {

    @ModifyConstant(method = "generate", constant = @Constant(intValue = 65536), require = 0)
    private int chunker$deferBuffer(int length, @Local(argsOnly = true) World world) {
        return ChunkAccess.generatingIn(world) ? 0 : length;
    }

    // Both generators only use the 65536-block buffer after passing the spawn check (at the 2-chunk search radius).
    // Allocate it lazily per invocation so nested or substituted generators each get their own array.
    @Inject(method = "generate", at = @At(value = "CONSTANT", args = "intValue=2"), require = 1, allow = 1)
    private void chunker$allocateBuffer(CallbackInfo callback, @Local(ordinal = 0) LocalRef<Block[]> blocks) {
        if (blocks.get().length == 0) blocks.set(new Block[65536]);
    }
}
