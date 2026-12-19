package dev.chunker.integration;

import java.util.concurrent.ArrayBlockingQueue;

import net.minecraft.world.WorldServer;

import dev.chunker.area.ChunkPos;
import dev.chunker.integration.rwg.RwgSurface;
import dev.chunker.integration.vegetation.RwgVegetation;
import dev.chunker.terrain.PreviewSource;
import dev.chunker.terrain.Snapshots;
import dev.chunker.terrain.TerrainFrame;
import rwg2.world.ChunkManagerRealistic;

public class RwgPreview implements PreviewSource.Detached {

    private final ArrayBlockingQueue<RwgSurface> available;
    private final RwgVegetation vegetation;

    public static PreviewSource create(WorldServer world, int workers) {
        if (!(world.getWorldChunkManager() instanceof ChunkManagerRealistic)) return null;
        return new RwgPreview(
            world.getSeed(),
            "RWG2_CONTINENTS".equalsIgnoreCase(
                world.getWorldInfo()
                    .getTerrainType()
                    .getWorldTypeName()),
            workers);
    }

    public RwgPreview(long seed, boolean continents, int workers) {
        available = new ArrayBlockingQueue<>(workers);
        vegetation = new RwgVegetation(seed);
        var ids = Snapshots.blockIds();
        for (int i = 0; i < workers; i++) available.add(new RwgSurface(seed, continents, ids));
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
