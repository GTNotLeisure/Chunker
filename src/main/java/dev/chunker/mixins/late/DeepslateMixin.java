package dev.chunker.mixins.late;

import net.minecraft.block.BlockStone;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.integration.SectionStorage;
import dev.chunker.server.ChunkAccess;
import ganymedes01.etfuturum.ModBlocks;
import ganymedes01.etfuturum.blocks.BlockDeepslate;
import ganymedes01.etfuturum.configuration.configs.ConfigWorld;
import ganymedes01.etfuturum.world.EtFuturumLateWorldGenerator;

@Mixin(value = EtFuturumLateWorldGenerator.class, remap = false)
public abstract class DeepslateMixin {

    // Resume the original loop at the first non-stone cell. The random transition, including draws
    // for missing sections, and the separate cross-chunk redo pass never enter the prefix writer.
    // The third zero initializes Z. Launch transformers renumber slots but retain the X and Y names.
    @ModifyExpressionValue(
        method = "doDeepslateGen",
        at = @At(value = "CONSTANT", args = "intValue=0", ordinal = 2),
        require = 0)
    private int chunker$stonePrefix(int z, @Local(argsOnly = true) Chunk chunk, @Local(name = "y") int y,
        @Local ExtendedBlockStorage section, @Local(name = "x") int x) throws Throwable {
        if (z != 0 || section == null
            || y >= ConfigWorld.deepslateMaxY - 4
            || !ConfigWorld.deepslateReplacesStones
            || chunk.getClass() != Chunk.class
            || !ChunkAccess.generatingIn(chunk.worldObj)
            || !EtFuturumLateWorldGenerator.class.equals(getClass())
            || Blocks.stone.getClass() != BlockStone.class
            || Blocks.stone.getMaterial() == Material.air
            || Blocks.stone == ModBlocks.TUFF.get()) return z;
        var target = ModBlocks.DEEPSLATE.get();
        if (target == null || target.getClass() != BlockDeepslate.class) return z;
        return SectionStorage.replaceStonePrefix(section, x, y & 15, target);
    }
}
