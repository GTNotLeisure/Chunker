package dev.chunker.api.worldgen;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

/**
 * Optional adapter for a mod's own provider. Activation runs in the real provideChunk call.
 * Implementations retain responsibility for events, biome storage, skylight and validation.
 */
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
