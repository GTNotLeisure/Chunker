package dev.chunker.terrain;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.gen.ChunkProviderEnd;
import net.minecraft.world.gen.ChunkProviderGenerate;
import net.minecraft.world.gen.ChunkProviderHell;

import dev.chunker.area.ChunkPos;
import dev.chunker.integration.Mods;
import dev.chunker.integration.RwgPreview;

public class PreviewSources {

    private final List<Function<WorldServer, PreviewSource>> factories = new ArrayList<>();

    public void register(Function<WorldServer, PreviewSource> factory) {
        factories.add(factory);
    }

    public PreviewSource create(WorldServer world) {
        return create(world, 1);
    }

    public PreviewSource create(WorldServer world, int workers) {
        for (var factory : factories) {
            var source = factory.apply(world);
            if (source != null) return source;
        }
        var provider = world.theChunkProviderServer.currentChunkProvider;
        if (provider instanceof PreviewSource source) return source;
        if (Mods.RWG2.isModLoaded()) {
            var source = RwgPreview.create(world, workers);
            if (source != null) return source;
        }
        if (provider instanceof ChunkProviderGenerate) {
            var generator = new ChunkProviderGenerate(world, world.getSeed(), false);
            var blocks = new Block[65536];
            var gravel = Snapshots.material(Blocks.gravel, 0);
            return (dimension, pos) -> {
                generator.func_147424_a(pos.x(), pos.z(), blocks);
                var data = biomes(world, pos);
                int[] ids = new int[TerrainFrame.COLUMNS];
                long[] surface = new long[TerrainFrame.COLUMNS];
                for (int i = 0; i < surface.length; i++) {
                    int start = ((i & 15) * 16 + (i >> 4)) * 256;
                    int y = 255;
                    while (y > 0 && blocks[start + y] != Blocks.stone) y--;
                    ids[i] = data[i].biomeID;
                    surface[i] = Snapshots.surface(Snapshots.surfaceMaterial(data[i]), gravel, y, 62);
                }
                return new TerrainFrame(dimension, pos, ids, surface, null);
            };
        }
        if (provider instanceof ChunkProviderHell) {
            var generator = new ChunkProviderHell(world, world.getSeed());
            var blocks = new Block[32768];
            return (dimension, pos) -> {
                generator.func_147419_a(pos.x(), pos.z(), blocks);
                return volume(dimension, pos, blocks, biomes(world, pos), true);
            };
        }
        if (provider instanceof ChunkProviderEnd) {
            var generator = new ChunkProviderEnd(world, world.getSeed());
            var blocks = new Block[32768];
            return (dimension, pos) -> {
                var data = biomes(world, pos);
                generator.func_147420_a(pos.x(), pos.z(), blocks, data);
                return volume(dimension, pos, blocks, data, false);
            };
        }
        return (dimension, pos) -> null;
    }

    private static BiomeGenBase[] biomes(WorldServer world, ChunkPos pos) {
        return world.getWorldChunkManager()
            .loadBlockGeneratorData(null, pos.x() << 4, pos.z() << 4, 16, 16);
    }

    private static TerrainFrame volume(int dimension, ChunkPos pos, Block[] blocks, BiomeGenBase[] data, boolean hell) {
        var ids = new int[TerrainFrame.COLUMNS];
        var sections = new long[TerrainFrame.SECTIONS][];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = data[i].biomeID;
            int start = ((i & 15) * 16 + (i >> 4)) * 128;
            for (int y = 0; y < 128; y++) {
                Block block = blocks[start + y];
                if (block == null || block == Blocks.air) continue;
                int sy = y >> 4;
                if (sections[sy] == null) sections[sy] = new long[TerrainFrame.CELLS];
                sections[sy][(y & 15) * 256 + i] = TerrainFrame
                    .voxel(Snapshots.material(block, 0), 0, hell && block == Blocks.lava ? 15 : 0);
            }
        }
        return new TerrainFrame(dimension, pos, ids, null, sections);
    }
}
