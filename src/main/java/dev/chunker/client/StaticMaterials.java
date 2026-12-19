package dev.chunker.client;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.world.IBlockAccess;

import dev.chunker.mixins.late.ConnectedTexturesAccessor;
import dev.chunker.mixins.late.VisualConnectionsAccessor;
import dev.chunker.terrain.TerrainFrame;

public class StaticMaterials {

    @FunctionalInterface
    public interface Palette {

        long register(long state) throws Exception;
    }

    private static final long DYNAMIC = -1;
    private static final int CACHE_SIZE = 4096;
    private final Palette palette;
    private final long[] keys = new long[CACHE_SIZE];
    private final long[] entries = new long[CACHE_SIZE];

    public StaticMaterials(Palette palette) {
        this.palette = palette;
    }

    public long[] map(long[] cells, long[] biomes, boolean sky) throws Exception {
        var result = new long[TerrainFrame.CELLS];
        long previous = 0, bits = 0;
        for (int n = 0; n < cells.length; n++) {
            long value = cells[n], state = value >>> 8;
            if (state != previous) {
                bits = lookup(state);
                if (bits == DYNAMIC) return null;
                previous = state;
            }
            long light = (value & 15) << 60;
            if (sky) light |= (value & 240) << 52;
            result[n] = bits | biomes[n & 255] | light;
        }
        return result;
    }

    private long lookup(long state) throws Exception {
        if (state == 0) return 0;
        int slot = (TerrainFrame.id(state) * 31 + TerrainFrame.meta(state)) & (CACHE_SIZE - 1);
        if (keys[slot] == state) return entries[slot];
        var block = Block.getBlockById(TerrainFrame.id(state));
        long bits = block != null && ordinary(block, TerrainFrame.meta(state)) ? palette.register(state) : DYNAMIC;
        keys[slot] = state;
        entries[slot] = bits;
        return bits;
    }

    private static boolean ordinary(Block block, int meta) {
        try {
            if (block.getUseNeighborBrightness() || block.getMaterial() == Material.air
                || block.hasTileEntity(meta)
                || VisualConnectionsAccessor.chunker$handles(block)
                || ConnectedTexturesAccessor.chunker$applies(block, meta)) return false;
            var type = block.getClass();
            return inherited(type, "isAir") && inherited(type, "getLightOpacity");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            return false;
        }
    }

    private static boolean inherited(Class<?> type, String method) throws NoSuchMethodException {
        return type.getMethod(method, IBlockAccess.class, int.class, int.class, int.class)
            .getDeclaringClass() == Block.class;
    }
}
