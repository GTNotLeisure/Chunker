package dev.chunker.api.worldgen;

import java.util.Optional;

import net.minecraft.world.chunk.Chunk;

import dev.chunker.integration.SectionStorage;
import dev.chunker.server.ChunkAccess;

/**
 * Detached 16-cube of numeric block states. Local X, Y and Z are in [0, 15]. Numeric IDs are
 * specific to the running registry. The snapshot has no access to a world, blocks or tile entities.
 */
public class SectionSnapshot {

    private final int chunkX, layer, chunkZ;
    private final byte[][] states;

    private SectionSnapshot(int chunkX, int layer, int chunkZ, byte[][] states) {
        this.chunkX = chunkX;
        this.layer = layer;
        this.chunkZ = chunkZ;
        this.states = states;
    }

    /**
     * Copy a section during a server capture. Request neighbors through PopulationRegion.chunk first
     * so their publication is tracked. A missing section reads as air. An unsupported layout declines.
     */
    public static Optional<SectionSnapshot> capture(Chunk chunk, int layer) {
        if ((layer & ~15) != 0) throw new IndexOutOfBoundsException(layer);
        if (!supported(chunk)) return Optional.empty();
        var section = chunk.getBlockStorageArray()[layer];
        byte[][] states = null;
        if (section != null) {
            states = SectionStorage.copy(section);
            if (states == null) return Optional.empty();
        }
        return Optional.of(new SectionSnapshot(chunk.xPosition, layer, chunk.zPosition, states));
    }

    private static boolean supported(Chunk chunk) {
        if (chunk == null || chunk.getClass() != Chunk.class || !ChunkAccess.generatingIn(chunk.worldObj)) return false;
        var sections = chunk.getBlockStorageArray();
        return sections != null && sections.length == 16;
    }

    /**
     * Compare the complete storage layout at the original location on the owner. Use after a successful
     * publication-bound claim. The result expires at the next write or callback. Light is not included.
     */
    public boolean matches(Chunk chunk) {
        if (!supported(chunk) || chunk.xPosition != chunkX || chunk.zPosition != chunkZ) return false;
        var section = chunk.getBlockStorageArray()[layer];
        if (section == null) return states == null;
        return states != null && SectionStorage.matches(section, states);
    }

    public int chunkX() {
        return chunkX;
    }

    public int layer() {
        return layer;
    }

    public int chunkZ() {
        return chunkZ;
    }

    private static int index(int x, int y, int z) {
        if (((x | y | z) & ~15) != 0) throw new IndexOutOfBoundsException("Outside section");
        return y << 8 | z << 4 | x;
    }

    private static int nibble(byte[] plane, int index) {
        return plane[index >> 1] >>> ((index & 1) << 2) & 15;
    }

    public int blockId(int x, int y, int z) {
        int i = index(x, y, z);
        if (states == null) return 0;
        int id = states[0][i] & 255;
        if (states[1] != null) id |= nibble(states[1], i) << 8;
        if (states[2] != null) id |= nibble(states[2], i) << 12;
        if (states[3] != null) id |= (states[3][i] & 255) << 16;
        return id;
    }

    public int metadata(int x, int y, int z) {
        int i = index(x, y, z);
        if (states == null) return 0;
        int metadata = nibble(states[4], i);
        if (states[5] != null) metadata |= nibble(states[5], i) << 4;
        if (states[6] != null) metadata |= (states[6][i] & 255) << 8;
        return metadata;
    }
}
