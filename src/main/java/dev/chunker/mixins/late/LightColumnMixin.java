package dev.chunker.mixins.late;

import net.minecraft.world.EnumSkyBlock;

import org.embeddedt.archaicfix.lighting.collections.PooledLongQueue;
import org.embeddedt.archaicfix.lighting.world.lighting.LightingEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import dev.chunker.integration.GenerationLighting.Queue;

@Mixin(value = LightingEngine.class, remap = false)
public abstract class LightColumnMixin implements Queue {

    @Unique
    private static final int chunker$limit = 1 << 22;

    @Shadow
    @Final
    private PooledLongQueue[] queuedLightUpdates;

    @Shadow
    private boolean updating;

    @Shadow
    public abstract void processLightUpdates();

    @Shadow
    protected abstract void acquireLock();

    @Shadow
    protected abstract void releaseLock();

    @Shadow
    private static long encodeWorldCoord(long x, long y, long z) {
        throw new AssertionError();
    }

    @Override
    public void chunker$finishLighting() {
        // A notification during propagation can itself cause a chunk to unload.
        if (!updating) processLightUpdates();
    }

    @Override
    public boolean chunker$queuePair(int x, int y, int z) {
        acquireLock();
        try {
            var sky = queuedLightUpdates[EnumSkyBlock.Sky.ordinal()];
            var block = queuedLightUpdates[EnumSkyBlock.Block.ordinal()];
            if (sky.size() >= chunker$limit - 1 || block.size() >= chunker$limit - 1) return false;
            long key = encodeWorldCoord(x, y, z);
            sky.add(key);
            block.add(key);
            return true;
        } finally {
            releaseLock();
        }
    }

    @Override
    public boolean chunker$queueColumn(EnumSkyBlock type, int x, int z, int start, int end) {
        if (start < 0 || end > 256 || end <= start) return false;
        acquireLock();
        try {
            var queue = queuedLightUpdates[type.ordinal()];
            // Leave a capacity-triggered flush at its exact native position, including
            // any queries issued by a callback while the queue is being processed.
            if (queue.size() >= chunker$limit - (end - start)) return false;
            long key = encodeWorldCoord(x, start, z);
            for (int y = start; y < end; y++, key += 1L << 52) queue.add(key);
            return true;
        } finally {
            releaseLock();
        }
    }
}
