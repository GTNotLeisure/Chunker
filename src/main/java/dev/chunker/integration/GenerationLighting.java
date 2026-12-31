package dev.chunker.integration;

import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;

import org.embeddedt.archaicfix.lighting.api.ILightingEngineProvider;

import dev.chunker.server.ChunkAccess;

/** Finish the two native FIFOs in sky then block order. Only loaded for the supported light engine. */
public class GenerationLighting {

    public interface Queue {

        boolean chunker$queueColumn(EnumSkyBlock type, int x, int z, int start, int end);

        boolean chunker$queuePair(int x, int y, int z);

        void chunker$finishLighting();
    }

    private GenerationLighting() {}

    /** Half-open interval, in the exact order used by both vertical relight loops. */
    public static boolean queue(World world, EnumSkyBlock type, int x, int z, int start, int end) {
        if (start < 0 || end <= 0
            || end > 256
            || start >= end - 1
            || type == null
            || x < -30_000_000
            || z < -30_000_000
            || x >= 30_000_000
            || z >= 30_000_000
            || ChunkAccess.populationBatch(world) == null
            || !BuriedLight.supported()) return false;
        return world instanceof ILightingEngineProvider provider && provider.getLightingEngine() instanceof Queue batch
            && batch.chunker$queueColumn(type, x, z, start, end);
    }

    public static boolean queuePair(World world, int x, int y, int z) {
        return (y & ~255) == 0 && !world.provider.hasNoSky
            && world instanceof ILightingEngineProvider provider
            && provider.getLightingEngine() instanceof Queue batch
            && batch.chunker$queuePair(x, y, z);
    }

    public static void finish(WorldServer world) {
        if (world instanceof ILightingEngineProvider provider && provider.getLightingEngine() instanceof Queue batch)
            batch.chunker$finishLighting();
    }
}
