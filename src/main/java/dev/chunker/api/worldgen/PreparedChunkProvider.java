package dev.chunker.api.worldgen;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

/** Providers handle validation, events, biome storage and skylight during activation in provideChunk. */
public interface PreparedChunkProvider<T> extends IChunkProvider {

    World generationWorld();

    GenerationStep<T> terrainStep();

    Chunk activate(T terrain, int chunkX, int chunkZ);

    Chunk provideNative(int chunkX, int chunkZ);

    @Override
    default Chunk provideChunk(int chunkX, int chunkZ) {
        var plan = terrainStep().take(generationWorld(), this, chunkX, chunkZ);
        return plan.isPresent() ? activate(plan.get(), chunkX, chunkZ) : provideNative(chunkX, chunkZ);
    }
}
