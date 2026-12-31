package dev.chunker.mixins.early;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.block.BlockAir;
import net.minecraft.block.BlockDirt;
import net.minecraft.block.BlockGravel;
import net.minecraft.init.Blocks;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.gen.feature.WorldGenMinable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import dev.chunker.integration.ExtendedBlocks;
import dev.chunker.integration.OrePlanning;
import dev.chunker.integration.OrePlanning.Vein;
import dev.chunker.integration.RandomSeed;
import dev.chunker.server.ChunkAccess;
import dev.chunker.server.ChunkAccess.Batch;
import dev.chunker.terrain.InitialSection;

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
    @Unique
    private static final ThreadLocal<double[]> chunker$buffers = new ThreadLocal<>();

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
        if (size < 8 || size >= chunker$profiles.length
            || !ChunkAccess.generatingIn(world)
            || !getClass().equals(WorldGenMinable.class)) return;

        var batch = ChunkAccess.populationBatch(world);
        var plan = size == 32 && batch != null && (field_150519_a == Blocks.dirt || field_150519_a == Blocks.gravel)
            ? OrePlanning.take(world, startX, endX, startY, endY, startZ, endZ)
            : null;
        if (batch != null && RandomSeed.standardDoubles(random)
            && field_150518_c == Blocks.stone
            && y >= 64
            && y < 256
            && Blocks.air.getClass() == BlockAir.class) {
            int margin = (size + 23) >> 4;
            if (batch.emptyVolume(
                world,
                (int) Math.floor(Math.min(startX, endX)) - margin,
                (int) Math.min(startY, endY) - margin,
                (int) Math.floor(Math.min(startZ, endZ)) - margin,
                (int) Math.floor(Math.max(startX, endX)) + margin,
                (int) Math.max(startY, endY) + margin,
                (int) Math.floor(Math.max(startZ, endZ)) + margin)) {
                RandomSeed.skipDoubles(random, size + 1);
                callback.setReturnValue(true);
                return;
            }
        }

        // A nested generator must never overwrite the distances of its caller.
        var distances = chunker$buffers.get();
        if (distances == null) distances = new double[2 * ((chunker$profiles.length - 1) / 8 + 3)];
        else chunker$buffers.set(null);
        try {
            chunker$place(world, random, size, startX, endX, startY, endY, startZ, endZ, distances, plan);
        } finally {
            chunker$buffers.set(distances);
        }
        callback.setReturnValue(true);
    }

    @Unique
    private void chunker$place(World world, Random random, int size, double startX, double endX, double startY,
        double endY, double startZ, double endZ, double[] distances, Vein plan) {
        var profile = chunker$profile(size);
        var batch = ChunkAccess.populationBatch(world);
        boolean stone = batch != null && field_150518_c == Blocks.stone
            && Blocks.air.getClass() == BlockAir.class
            && Blocks.dirt.getClass() == BlockDirt.class
            && Blocks.gravel.getClass() == BlockGravel.class;
        boolean directRows = plan != null && stone
            && Block.getBlockById(0) == Blocks.air
            && Block.getBlockById(3) == Blocks.dirt
            && Block.getBlockById(13) == Blocks.gravel;
        // The sphere diameter is at most size / 8 + 1.
        int stride = size / 8 + 3;
        // A power-of-two divisor shifts the exponent exactly. Other sizes retain vanilla's rounding order.
        boolean binary = (size & (size - 1)) == 0;
        double deltaX = endX - startX, deltaY = endY - startY, deltaZ = endZ - startZ;
        if (binary) {
            deltaX /= size;
            deltaY /= size;
            deltaZ /= size;
        }
        for (int step = 0; step <= size; step++) {
            double scale = random.nextDouble() * size / 16.0;
            double radius = (profile[step] * scale + 1.0) / 2.0;
            // A callback can advance either RNG between spheres. Never consume a second draw on a mismatch.
            if (plan != null) {
                if (stone && plan.matches(step, radius)) {
                    chunker$rows(world, batch, plan, step, directRows);
                    continue;
                }
                plan = null;
            }
            double cx = startX + (binary ? deltaX * step : deltaX * step / size);
            double cy = startY + (binary ? deltaY * step : deltaY * step / size);
            double cz = startZ + (binary ? deltaZ * step : deltaZ * step / size);
            // All terms are nonnegative and bounded. Allow 32 double epsilons for rounding in
            // either evaluation order. Only the narrow boundary band needs the original divisions.
            double squared = radius * radius;
            double tolerance = squared * 0x1.0p-47;
            double inner = squared - tolerance, outer = squared + tolerance;
            double floorY = Math.floor(cy), floorZ = Math.floor(cz);
            double dy = floorY + 0.5 - cy, dz = floorZ + 0.5 - cz;
            double nearestY = dy * dy, nearestZ = dz * dz;
            if (radius < 1.0) {
                double floorX = Math.floor(cx), dx = floorX + 0.5 - cx;
                double nearest = dx * dx + nearestY + nearestZ;
                if (nearest >= outer) continue;
                // Moving one cell towards the next closest center adds (1 - |d|)^2 - d^2.
                // The largest absolute offset gives the smallest increase across the three axes.
                double offset = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
                if (nearest < inner && nearest + (1.0 - 2.0 * offset) >= outer) {
                    chunker$replace(world, batch, (int) floorX, (int) floorY, (int) floorZ);
                    continue;
                }
            }
            int firstX = chunker$first(cx, radius), lastX = chunker$last(cx, radius);
            int firstY = chunker$first(cy, radius), lastY = chunker$last(cy, radius);
            int firstZ = chunker$first(cz, radius), lastZ = chunker$last(cz, radius);
            for (int py = firstY; py <= lastY; py++) distances[py - firstY] = chunker$squared(py + 0.5 - cy);
            for (int pz = firstZ; pz <= lastZ; pz++) distances[stride + pz - firstZ] = chunker$squared(pz + 0.5 - cz);

            // Each sphere has its own read window. A custom Random can mutate the world between spheres.
            ExtendedBlockStorage section = null;
            int previousX = 0, previousY = 0, previousZ = 0;
            // Iterate in vanilla's X/Y/Z order, including revisiting blocks where consecutive spheres overlap.
            for (int px = firstX; px <= lastX; px++) {
                double dx = chunker$squared(px + 0.5 - cx);
                if (dx + nearestY + nearestZ >= outer) continue;
                for (int py = firstY; py <= lastY; py++) {
                    double dxy = dx + distances[py - firstY];
                    if (dxy + nearestZ >= outer) continue;
                    for (int pz = firstZ; pz <= lastZ; pz++) {
                        double distance = dxy + distances[stride + pz - firstZ];
                        if (distance >= outer) continue;
                        if (distance >= inner
                            && chunker$squared((px + 0.5 - cx) / radius) + chunker$squared((py + 0.5 - cy) / radius)
                                + chunker$squared((pz + 0.5 - cz) / radius) >= 1.0)
                            continue;
                        if (stone && (py & ~255) == 0) {
                            if (((px ^ previousX | py ^ previousY | pz ^ previousZ) & ~15) != 0) {
                                section = null;
                                previousX = px;
                                previousY = py;
                                previousZ = pz;
                            }
                            section = chunker$stoneRow(world, batch, section, px, py, pz);
                        } else {
                            section = null;
                            chunker$replace(world, batch, px, py, pz);
                        }
                    }
                }
            }
        }
    }

    @Unique
    private void chunker$rows(World world, Batch batch, Vein plan, int step, boolean directRows) {
        if (directRows && plan.singleSection(step)) {
            chunker$localRows(world, batch, plan, step);
            return;
        }
        ExtendedBlockStorage section = null;
        int previousX = 0, previousY = 0, previousZ = 0;
        int end = plan.offset(step + 1);
        for (int i = plan.offset(step); i < end; i++) {
            int row = plan.row(i);
            int x = plan.x(row), y = plan.y(row), z = plan.z(row);
            int last = z + (row >>> 12);
            if ((y & ~255) != 0) {
                section = null;
                for (; z <= last; z++) chunker$replace(world, batch, x, y, z);
                continue;
            }
            while (z <= last) {
                if (((x ^ previousX | y ^ previousY | z ^ previousZ) & ~15) != 0) {
                    section = null;
                    previousX = x;
                    previousY = y;
                    previousZ = z;
                }
                // Keep the section only across negative reads. An actual placement can replace
                // any later cell or the section itself, even within this short interval.
                if (directRows && z < last && (z & 15) != 15 && section instanceof InitialSection view) {
                    int base = z & ~15;
                    int limit = Math.min(16, last - base + 1);
                    int next = view.chunker$nextOreCandidate(x & 15, y & 15, z - base, limit);
                    z = base + next;
                    if (next == limit) continue;
                }
                section = chunker$stoneRow(world, batch, section, x, y, z);
                z++;
            }
        }
    }

    // The worker proved that every row and both endpoints are in one legal section. Reacquire
    // storage after each possible callback. A missing section in a loaded chunk is entirely air.
    @Unique
    private void chunker$localRows(World world, Batch batch, Vein plan, int step) {
        ExtendedBlockStorage section = null;
        int end = plan.offset(step + 1);
        for (int i = plan.offset(step); i < end; i++) {
            int row = plan.row(i);
            int x = plan.x(row), y = plan.y(row), z = plan.z(row);
            int base = z & ~15;
            int limit = (z & 15) + (row >>> 12) + 1;
            for (int local = z & 15; local < limit; local++) {
                if (section == null) {
                    var chunk = batch.loadedColumn(x, z);
                    if (chunk == null || y >> 4 >= chunk.getBlockStorageArray().length) {
                        chunker$replace(world, batch, x, y, base + local);
                        continue;
                    }
                    section = chunk.getBlockStorageArray()[y >> 4];
                    if (section == null) return;
                    if (section.getClass() != ExtendedBlockStorage.class) {
                        section = null;
                        chunker$replace(world, batch, x, y, base + local);
                        continue;
                    }
                }
                if (section instanceof InitialSection view) {
                    local = view.chunker$nextOreCandidate(x & 15, y & 15, local, limit);
                    if (local == limit) break;
                }
                section = chunker$stoneRow(world, batch, section, x, y, base + local);
            }
        }
    }

    // Overlapping spheres frequently revisit dirt or gravel. Only the standard negative checks
    // can retain the section. Invalidate it on every world write, unknown block or provider lookup.
    @Unique
    private ExtendedBlockStorage chunker$stoneRow(World world, Batch batch, ExtendedBlockStorage section, int x, int y,
        int z) {
        if (section == null) {
            var chunk = batch.loadedColumn(x, z);
            if (chunk == null || y >> 4 >= chunk.getBlockStorageArray().length) {
                chunker$replace(world, batch, x, y, z);
                return null;
            }
            section = chunk.getBlockStorageArray()[y >> 4];
            if (section == null) return null;
            if (section.getClass() != ExtendedBlockStorage.class) {
                chunker$replace(world, batch, x, y, z);
                return null;
            }
        }
        var block = ExtendedBlocks.read(section, x & 15, y & 15, z & 15);
        if (block == Blocks.dirt || block == Blocks.gravel || block == Blocks.air) return section;
        if (block == Blocks.stone) chunker$tryOre(world, block, x, y, z);
        else chunker$replace(world, batch, x, y, z);
        return null;
    }

    @Unique
    private void chunker$replace(World world, Batch batch, int x, int y, int z) {
        var block = batch == null ? world.getBlock(x, y, z) : batch.block(world, x, y, z);
        chunker$tryOre(world, block, x, y, z);
    }

    @Unique
    private void chunker$tryOre(World world, Block block, int x, int y, int z) {
        if (block.isReplaceableOreGen(world, x, y, z, field_150518_c))
            world.setBlock(x, y, z, field_150519_a, mineableBlockMeta, 2);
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
    private static double chunker$squared(double offset) {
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
