package dev.chunker.integration;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import dev.chunker.terrain.InitialSection;

public class ExtendedBlocks {

    private ExtendedBlocks() {}

    // Neither a section nor its planes may be cached across a block callback.
    public static Block read(Chunk chunk, int x, int y, int z) {
        if (chunk.getClass() != Chunk.class) return chunk.getBlock(x, y, z);
        var sections = chunk.getBlockStorageArray();
        int layer = y >> 4;
        if (layer < 0 || layer >= sections.length || sections[layer] == null) return Blocks.air;
        return read(sections[layer], x, y & 15, z);
    }

    public static Block read(ExtendedBlockStorage section, int x, int y, int z) {
        if (SectionStorage.supportsLocalIds() && section.getClass() == ExtendedBlockStorage.class
            && section instanceof InitialSection view) {
            int id = view.chunker$localId(y << 8 | z << 4 | x);
            if (id >= 0) return Block.getBlockById(id);
        }
        return section.getBlockByExtId(x, y, z);
    }
}
