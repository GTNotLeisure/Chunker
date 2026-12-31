package dev.chunker.integration;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.block.BlockDynamicLiquid;
import net.minecraft.block.BlockStaticLiquid;
import net.minecraft.block.BlockStone;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import cpw.mods.fml.common.Loader;
import dev.chunker.terrain.InitialSection;
import dev.chunker.terrain.PackedNibbles;

/** Access the installed section layout without calling the vanilla getters disabled by EndlessIDs. */
public class SectionStorage {

    private static final byte[] ZERO = new byte[4096];
    private static final boolean VANILLA = !Mods.ENDLESS_IDS.isModLoaded();
    private static final boolean EXTENDED = supportsExtendedIds();
    private static final boolean COFH_WATER = supportsWater();
    private static final Block STILL = water(Blocks.water, BlockStaticLiquid.class, "cofh.asmhooks.block.BlockWater");
    private static final Block FLOWING = water(
        Blocks.flowing_water,
        BlockDynamicLiquid.class,
        "cofh.asmhooks.block.BlockTickingWater");
    private static final MethodHandle IDS = getter("eid$getB1", byte[].class);
    private static final MethodHandle LOW = getter("eid$getB2Low", NibbleArray.class);
    private static final MethodHandle METADATA = getter("eid$getM1Low", NibbleArray.class);
    private static final MethodHandle HIGH = getter("eid$getB2High", NibbleArray.class);
    private static final MethodHandle TOP = getter("eid$getB3", byte[].class);
    private static final MethodHandle DATA_HIGH = getter("eid$getM1High", NibbleArray.class);
    private static final MethodHandle DATA_TOP = getter("eid$getM2", byte[].class);

    private static final MethodHandle READ_ID = lookup(
        "eid$getID",
        MethodType.methodType(int.class, int.class, int.class, int.class));
    private static final MethodHandle WRITE_ID = lookup(
        "eid$setID",
        MethodType.methodType(void.class, int.class, int.class, int.class, int.class));

    private SectionStorage() {}

    public static boolean supportsLocalIds() {
        return VANILLA || HIGH != null;
    }

    // GTNH replaces both water blocks. CoFHCore overrides placement and block equality only.
    // Never use this check to skip onBlockAdded or any other live-world callback.
    private static boolean supportsWater() {
        var mod = Loader.instance()
            .getIndexedModList()
            .get("CoFHCore");
        return mod != null && "1.7.10R3.1.4".equals(mod.getVersion());
    }

    private static Block water(Block block, Class<?> vanilla, String replacement) {
        var type = block.getClass();
        return type == vanilla || COFH_WATER && type.getSuperclass() == vanilla
            && type.getName()
                .equals(replacement) ? block : null;
    }

    public static boolean stillWater(Block block) {
        return block == STILL && block == Blocks.water;
    }

    public static boolean flowingWater(Block block) {
        return block == FLOWING && block == Blocks.flowing_water;
    }

    private static boolean supportsExtendedIds() {
        var mod = Loader.instance()
            .getIndexedModList()
            .get(Mods.ENDLESS_IDS.getID());
        return mod != null && "1.7.4".equals(mod.getVersion());
    }

    private static MethodHandle getter(String name, Class<?> type) {
        return lookup(name, MethodType.methodType(type));
    }

    private static MethodHandle lookup(String name, MethodType type) {
        if (!EXTENDED) return null;
        try {
            return MethodHandles.publicLookup()
                .findVirtual(ExtendedBlockStorage.class, name, type);
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            return null;
        }
    }

    /**
     * Replace the uninterrupted Z prefix of vanilla stone. The caller has verified a deterministic
     * replacement with no per-cell side effects. Both blocks contribute one non-ticking entry.
     * A failed setter must unwind the caller, never replay an already modified row.
     */
    public static int replaceStonePrefix(ExtendedBlockStorage section, int x, int y, Block target) throws Throwable {
        if (READ_ID == null || WRITE_ID == null
            || ((x | y) & ~15) != 0
            || section == null
            || target == null
            || section.getClass() != ExtendedBlockStorage.class
            || Blocks.stone.getClass() != BlockStone.class
            || Blocks.stone.getTickRandomly()
            || target == Blocks.air
            || target.getTickRandomly()
            || (int) READ_ID.invokeExact(section, x, y, 0) != 1) return 0;
        int id = Block.getIdFromBlock(target);
        if (id <= 1 || id > 4095
            || Block.getBlockById(id) != target
            || Block.getBlockById(1) != Blocks.stone
            || Block.getIdFromBlock(Blocks.stone) != 1) return 0;
        // Let EndlessIDs allocate the high plane on the first write. Subsequent writes in a
        // standard twelve-bit section need only the low byte and two half bytes at a fixed stride.
        WRITE_ID.invokeExact(section, x, y, 0, id);
        section.setExtBlockMetadata(x, y, 0, 0);
        if (IDS != null && LOW != null
            && METADATA != null
            && HIGH != null
            && DATA_HIGH != null
            && (NibbleArray) HIGH.invokeExact(section) == null
            && (NibbleArray) DATA_HIGH.invokeExact(section) == null) {
            var ids = (byte[]) IDS.invokeExact(section);
            var low = (NibbleArray) LOW.invokeExact(section);
            var metadata = (NibbleArray) METADATA.invokeExact(section);
            if (ids != null && ids.length == 4096 && low != null && packed(low) && metadata != null && packed(metadata))
                return replacePacked(ids, low.data, metadata.data, x, y, id);
        }
        int z = 1;
        while (z < 16 && (int) READ_ID.invokeExact(section, x, y, z) == 1) {
            WRITE_ID.invokeExact(section, x, y, z, id);
            section.setExtBlockMetadata(x, y, z, 0);
            z++;
        }
        return z;
    }

    private static int replacePacked(byte[] ids, byte[] high, byte[] metadata, int x, int y, int id) {
        int shift = (x & 1) << 2;
        int mask = 15 << shift;
        int bits = (id >>> 8) << shift;
        int slot = (y << 8 | x) + 16;
        for (int z = 1; z < 16; z++, slot += 16) {
            int pair = slot >> 1;
            if (ids[slot] != 1 || (high[pair] & mask) != 0) return z;
            ids[slot] = (byte) id;
            high[pair] |= (byte) bits;
            metadata[pair] &= (byte) ~mask;
        }
        return 16;
    }

    /** Check the layout again after every possible block callback. */
    public static boolean twelveBit(ExtendedBlockStorage section, NibbleArray low) {
        if (section == null || section.getClass() != ExtendedBlockStorage.class || low == null || !packed(low))
            return false;
        if (VANILLA) return true;
        if (HIGH == null) return false;
        try {
            return (NibbleArray) HIGH.invokeExact(section) == null;
        } catch (Throwable unavailable) {
            if (unavailable instanceof Error error && !(error instanceof LinkageError)) throw error;
            return false;
        }
    }

    private static boolean packed(NibbleArray plane) {
        return plane.getClass() == NibbleArray.class && plane instanceof PackedNibbles layout
            && layout.chunker$sectionLayout();
    }

    private static boolean clear(NibbleArray plane, int start, int end) {
        return packed(plane) && Arrays.equals(plane.data, start >> 1, end >> 1, ZERO, start >> 1, end >> 1);
    }

    // EndlessIDs reads each subsequent ID plane only if the preceding plane exists.
    public static boolean clearHigh(ExtendedBlockStorage section, NibbleArray low, int start, int end) {
        if (HIGH == null || TOP == null || !clear(low, start, end)) return false;
        try {
            var high = (NibbleArray) HIGH.invokeExact(section);
            if (high == null) return true;
            if (!clear(high, start, end)) return false;
            var top = (byte[]) TOP.invokeExact(section);
            return top == null || top.length == 4096 && Arrays.equals(top, start, end, ZERO, start, end);
        } catch (Throwable unavailable) {
            if (unavailable instanceof Error error && !(error instanceof LinkageError)) throw error;
            return false;
        }
    }

    public static byte[][] copy(ExtendedBlockStorage section) {
        return section.getClass() == ExtendedBlockStorage.class && section instanceof InitialSection view
            ? view.chunker$copyStates()
            : null;
    }

    public static boolean matches(ExtendedBlockStorage section, byte[][] states) {
        return section.getClass() == ExtendedBlockStorage.class && section instanceof InitialSection view
            && view.chunker$matchesStates(states);
    }

    public static byte[][] copy(ExtendedBlockStorage section, byte[] ids, NibbleArray low, NibbleArray metadata) {
        var states = new byte[7][];
        return access(section, ids, low, metadata, states, true) ? states : null;
    }

    public static boolean matches(ExtendedBlockStorage section, byte[] ids, NibbleArray low, NibbleArray metadata,
        byte[][] states) {
        return states != null && states.length == 7 && access(section, ids, low, metadata, states, false);
    }

    private static boolean access(ExtendedBlockStorage section, byte[] ids, NibbleArray low, NibbleArray metadata,
        byte[][] states, boolean copy) {
        if (ids == null || ids.length != 4096 || metadata == null || !packed(metadata) || low != null && !packed(low))
            return false;
        NibbleArray high = null, dataHigh = null;
        byte[] top = null, dataTop = null;
        if (!VANILLA) {
            if (HIGH == null || TOP == null || DATA_HIGH == null || DATA_TOP == null) return false;
            try {
                high = (NibbleArray) HIGH.invokeExact(section);
                top = (byte[]) TOP.invokeExact(section);
                dataHigh = (NibbleArray) DATA_HIGH.invokeExact(section);
                dataTop = (byte[]) DATA_TOP.invokeExact(section);
            } catch (Throwable unavailable) {
                if (unavailable instanceof Error error && !(error instanceof LinkageError)) throw error;
                return false;
            }
            if (high != null && (low == null || !packed(high)) || top != null && (high == null || top.length != 4096)
                || dataHigh != null && !packed(dataHigh)
                || dataTop != null && (dataHigh == null || dataTop.length != 4096)) return false;
        }
        return plane(states, 0, ids, copy) && plane(states, 1, low == null ? null : low.data, copy)
            && plane(states, 2, high == null ? null : high.data, copy)
            && plane(states, 3, top, copy)
            && plane(states, 4, metadata.data, copy)
            && plane(states, 5, dataHigh == null ? null : dataHigh.data, copy)
            && plane(states, 6, dataTop, copy);
    }

    private static boolean plane(byte[][] states, int index, byte[] source, boolean copy) {
        if (!copy) return Arrays.equals(source, states[index]);
        states[index] = source == null ? null : source.clone();
        return true;
    }
}
