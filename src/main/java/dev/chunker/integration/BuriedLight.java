package dev.chunker.integration;

import net.minecraft.block.Block;
import net.minecraft.block.BlockDirt;
import net.minecraft.block.BlockGravel;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import cpw.mods.fml.common.Loader;
import dev.chunker.terrain.GeneratedChunk;

public class BuriedLight {

    private static final boolean SUPPORTED = detect();

    private BuriedLight() {}

    public static boolean supported() {
        return SUPPORTED;
    }

    private static boolean detect() {
        var mod = Loader.instance()
            .getIndexedModList()
            .get(Mods.ARCHAIC_FIX.getID());
        if (mod == null || !"0.8.2".equals(mod.getVersion()) || Loader.isModLoaded("DynamicLights")) return false;
        for (var type : World.class.getInterfaces()) {
            if (type.getName()
                .equals("org.embeddedt.archaicfix.lighting.api.ILightingEngineProvider")) return true;
        }
        return false;
    }

    // An opaque, non-emitting cell below the sky has a fixed point of zero in both channels,
    // independent of its neighbors. Read the actual post-callback block and the two stored values.
    // Existing updates, including propagation from other positions, remain in the engine's queues.
    public static boolean settled(Chunk chunk, int x, int y, int z, Block block) {
        return inert(block) && dark(chunk, x, y, z) && ExtendedBlocks.read(chunk, x & 15, y, z & 15) == block;
    }

    private static boolean inert(Block block) {
        return (block == Blocks.dirt && block.getClass() == BlockDirt.class
            || block == Blocks.gravel && block.getClass() == BlockGravel.class) && block.getLightOpacity() >= 15
            && block.getLightValue() == 0;
    }

    private static boolean dark(Chunk chunk, int x, int y, int z) {
        if (!SUPPORTED || chunk.getClass() != Chunk.class
            || !chunk.isChunkLoaded
            || !(chunk instanceof GeneratedChunk generated)
            || !generated.chunker$generated()
            || !chunk.isAtLocation(x >> 4, z >> 4)
            || (y & ~255) != 0
            || chunk.worldObj.provider.hasNoSky) return false;
        int lx = x & 15, ly = y & 15, lz = z & 15;
        if (chunk.canBlockSeeTheSky(lx, y, lz)) return false;
        var section = chunk.getBlockStorageArray()[y >> 4];
        return section != null && section.getClass() == ExtendedBlockStorage.class
            && section.getSkylightArray() != null
            && section.getBlocklightArray() != null
            && section.getExtSkylightValue(lx, ly, lz) == 0
            && section.getExtBlocklightValue(lx, ly, lz) == 0;
    }
}
