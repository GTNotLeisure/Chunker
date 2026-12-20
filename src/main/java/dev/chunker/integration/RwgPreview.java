package dev.chunker.integration;

import java.util.concurrent.ArrayBlockingQueue;

import net.minecraft.world.WorldServer;

import dev.chunker.area.ChunkPos;
import dev.chunker.integration.rwg.RwgNoise;
import dev.chunker.integration.rwg.RwgSurface;
import dev.chunker.integration.vegetation.RwgVegetation;
import dev.chunker.terrain.PreviewSource;
import dev.chunker.terrain.Snapshots;
import dev.chunker.terrain.TerrainFrame;
import rwg2.world.ChunkManagerRealistic;

public class RwgPreview implements PreviewSource.Reusable {

    private final ArrayBlockingQueue<RwgSurface> available;
    private final RwgVegetation vegetation;
    private final boolean simplex;

    public static PreviewSource create(WorldServer world, int workers) {
        if (!(world.getWorldChunkManager() instanceof ChunkManagerRealistic manager)) return null;
        boolean continents = "RWG2_CONTINENTS".equalsIgnoreCase(
            world.getWorldInfo()
                .getTerrainType()
                .getWorldTypeName());
        return RwgNoise.withMode(mode(manager), () -> new RwgPreview(world.getSeed(), continents, workers));
    }

    private static boolean mode(ChunkManagerRealistic manager) {
        // Fixed samplers keep their initial noise mode until restart, while dynamic samplers follow the live setting.
        return manager instanceof RwgNoise.Source source ? source.chunker$simplex() : RwgNoise.mode();
    }

    public RwgPreview(long seed, boolean continents, int workers) {
        simplex = RwgNoise.mode();
        available = new ArrayBlockingQueue<>(workers);
        var first = new RwgSurface(seed, continents, Snapshots.blockIds());
        vegetation = new RwgVegetation(seed);
        available.add(first);
        for (int i = 1; i < workers; i++) available.add(first.fork());
    }

    @Override
    public boolean valid(WorldServer world) {
        return world.getWorldChunkManager() instanceof ChunkManagerRealistic manager && simplex == mode(manager);
    }

    @Override
    public TerrainFrame sample(int dimension, ChunkPos pos) {
        var sampler = available.remove();
        try {
            return sampler.sample(dimension, pos, vegetation);
        } finally {
            available.add(sampler);
        }
    }
}
