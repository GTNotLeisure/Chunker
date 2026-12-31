package dev.chunker.api.worldgen;

import java.util.Random;

import net.minecraft.world.World;
import net.minecraft.world.chunk.IChunkProvider;

import cpw.mods.fml.common.IWorldGenerator;

/**
 * Register this instance with GameRegistry at the usual weight. Forge controls the RNG and generator order.
 * The adapter never retries a failed apply.
 */
public interface PreparedGenerator<T> extends IWorldGenerator {

    GenerationStep<T> step();

    void apply(T plan, Random random, int x, int z, World world, IChunkProvider generator, IChunkProvider provider);

    void generateNative(Random random, int x, int z, World world, IChunkProvider generator, IChunkProvider provider);

    @Override
    default void generate(Random random, int x, int z, World world, IChunkProvider generator, IChunkProvider provider) {
        var result = step().take(world, generator, x, z);
        if (result.isPresent()) apply(result.get(), random, x, z, world, generator, provider);
        else generateNative(random, x, z, world, generator, provider);
    }
}
