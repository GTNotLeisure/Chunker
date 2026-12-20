package dev.chunker.mixins.early;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.gen.feature.WorldGenMinable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import dev.chunker.server.ChunkAccess;

@Mixin(WorldGenMinable.class)
public abstract class OreVeinMixin {

    @Shadow
    private int numberOfBlocks;
    @Shadow(remap = false)
    private Block field_150519_a;
    @Shadow(remap = false)
    private Block field_150518_c;
    @Shadow(remap = false)
    private int mineableBlockMeta;

    @Unique
    private static final float[][] chunker$profiles = new float[65][];

    // Inject after vanilla computes the vein endpoints and random rolls; CAPTURE_FAILSOFT disables this fast path if
    // another mod alters the local variables.
    @Inject(
        method = "generate",
        slice = @Slice(
            from = @At(value = "INVOKE", target = "Ljava/util/Random;nextInt(I)I", ordinal = 1, remap = false),
            to = @At(value = "INVOKE", target = "Ljava/util/Random;nextDouble()D", remap = false)),
        at = @At(value = "CONSTANT", args = "intValue=0", ordinal = 0),
        locals = LocalCapture.CAPTURE_FAILSOFT,
        cancellable = true,
        require = 0)
    private void chunker$generateVein(World world, Random random, int x, int y, int z,
        CallbackInfoReturnable<Boolean> callback, float angle, double startX, double endX, double startZ, double endZ,
        double startY, double endY) {
        int size = numberOfBlocks;
        if (size < 24 || size >= chunker$profiles.length
            || !ChunkAccess.generatingIn(world)
            || !getClass().equals(WorldGenMinable.class)) return;

        var profile = chunker$profile(size);
        // The sphere diameter is at most size / 8 + 1; keep the scratch array local so nested block callbacks cannot
        // clobber it.
        int stride = size / 8 + 3;
        var distances = new double[2 * stride];
        for (int step = 0; step <= size; step++) {
            double cx = startX + (endX - startX) * step / size;
            double cy = startY + (endY - startY) * step / size;
            double cz = startZ + (endZ - startZ) * step / size;
            double scale = random.nextDouble() * size / 16.0;
            double radius = (profile[step] * scale + 1.0) / 2.0;
            int firstX = chunker$first(cx, radius), lastX = chunker$last(cx, radius);
            int firstY = chunker$first(cy, radius), lastY = chunker$last(cy, radius);
            int firstZ = chunker$first(cz, radius), lastZ = chunker$last(cz, radius);
            for (int py = firstY; py <= lastY; py++) distances[py - firstY] = chunker$distance(py, cy, radius);
            for (int pz = firstZ; pz <= lastZ; pz++) distances[stride + pz - firstZ] = chunker$distance(pz, cz, radius);

            // The voxel containing the sphere center has the minimum Z distance; skip the entire Z row only if even
            // that voxel is outside the sphere.
            double nearestZ = distances[stride + (int) Math.floor(cz) - firstZ];

            // Iterate in vanilla's X/Y/Z order, including revisiting blocks where consecutive spheres overlap.
            for (int px = firstX; px <= lastX; px++) {
                double dx = chunker$distance(px, cx, radius);
                for (int py = firstY; py <= lastY; py++) {
                    double dxy = dx + distances[py - firstY];
                    if (dxy + nearestZ >= 1.0) continue;
                    for (int pz = firstZ; pz <= lastZ; pz++) {
                        if (dxy + distances[stride + pz - firstZ] >= 1.0) continue;
                        if (world.getBlock(px, py, pz)
                            .isReplaceableOreGen(world, px, py, pz, field_150518_c))
                            world.setBlock(px, py, pz, field_150519_a, mineableBlockMeta, 2);
                    }
                }
            }
        }
        callback.setReturnValue(true);
    }

    // Voxel centers are offset by 0.5 blocks; include both boundary voxels and let the exact distance check break ties.
    @Unique
    private static int chunker$first(double center, double radius) {
        return (int) Math.ceil(center - radius - 0.5);
    }

    @Unique
    private static int chunker$last(double center, double radius) {
        return (int) Math.floor(center + radius - 0.5);
    }

    @Unique
    private static double chunker$distance(int coordinate, double center, double radius) {
        double offset = (coordinate + 0.5 - center) / radius;
        return offset * offset;
    }

    @Unique
    private static float[] chunker$profile(int size) {
        var profile = chunker$profiles[size];
        if (profile == null) {
            profile = new float[size + 1];
            for (int step = 0; step <= size; step++)
                profile[step] = MathHelper.sin(step * (float) Math.PI / size) + 1.0f;
            chunker$profiles[size] = profile;
        }
        return profile;
    }
}
