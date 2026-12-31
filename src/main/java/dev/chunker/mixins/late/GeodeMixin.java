package dev.chunker.mixins.late;

import java.util.List;

import net.minecraft.world.World;

import org.apache.commons.lang3.tuple.Pair;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;

import dev.chunker.integration.GeodePlanning;
import dev.chunker.integration.GeodeScan;
import dev.chunker.server.ChunkAccess;
import ganymedes01.etfuturum.core.utils.Utils;
import ganymedes01.etfuturum.core.utils.helpers.BlockPos;
import ganymedes01.etfuturum.core.utils.helpers.DoublePerlinNoiseSampler;
import ganymedes01.etfuturum.world.generate.feature.WorldGenGeode;

@Mixin(value = WorldGenGeode.class, remap = false)
public abstract class GeodeMixin {

    @Shadow
    @Final
    private double noiseMultiplier;

    @Redirect(
        method = { "func_76484_a", "generate" },
        at = @At(
            value = "INVOKE",
            target = "Lganymedes01/etfuturum/core/utils/helpers/BlockPos;iterate(Lganymedes01/etfuturum/core/utils/helpers/BlockPos;Lganymedes01/etfuturum/core/utils/helpers/BlockPos;)Ljava/lang/Iterable;"),
        require = 0)
    private Iterable<BlockPos> chunker$positions(BlockPos start, BlockPos end, @Local(argsOnly = true) World world,
        @Local(index = 7) List<Pair<BlockPos, Integer>> points, @Local(index = 9) DoublePerlinNoiseSampler sampler,
        @Local(index = 19) double threshold, @Share("scan") LocalBooleanRef scan) {
        if (!WorldGenGeode.class.equals(getClass()) || !ChunkAccess.generatingIn(world))
            return BlockPos.iterate(start, end);
        scan.set(true);
        return GeodePlanning.positions(world, start, end, points, sampler, noiseMultiplier, threshold);
    }

    @Redirect(
        method = { "func_76484_a", "generate" },
        at = @At(value = "INVOKE", target = "Lganymedes01/etfuturum/core/utils/Utils;invSqrt(D)D"),
        require = 0)
    private double chunker$inverseRoot(double distance, @Share("scan") LocalBooleanRef scan) {
        return scan.get() ? GeodeScan.inverseRoot(distance) : Utils.invSqrt(distance);
    }
}
