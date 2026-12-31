package dev.chunker.terrain;

import net.minecraft.block.Block;

public interface InitialSection {

    /** Copy a verified byte plane into a fresh, unpublished section. */
    default boolean chunker$install(byte[] ids, int blocks, int ticking) {
        return false;
    }

    /** Replace just the live ID at Forge's storage call, before its first metadata write. */
    default boolean chunker$writeBlock(int slot, Block block) {
        return false;
    }

    // Return the number of consecutive cells written in the current 16-block section.
    default int chunker$placeStoneRun(int x, int z, Block[] blocks, byte[] metadata, int offset) {
        return 0;
    }

    /** Only for verified, non-ticking bedrock or still water in a fresh provider section. */
    default int chunker$placeBaseRun(int x, int z, Block[] blocks, byte[] metadata, int offset) {
        return 0;
    }

    boolean chunker$placeStone(int x, int y, int z);

    /** True only when decoding a block ID needs no high planes. Never expose live ID arrays. */
    default boolean chunker$byteIdsOnly() {
        return false;
    }

    /** Read one live section slot. Return a negative value when the full decoder is required. */
    default int chunker$localId(int slot) {
        return -1;
    }

    /** The caller has verified that ID zero is air and the entire span is in this section. */
    default boolean chunker$airColumn(int slot, boolean ceiling) {
        return false;
    }

    /**
     * Return the target ID, or for a zero target, the union of its in-section support IDs shifted left by 12.
     * A negative result requires the full decoder.
     */
    default int chunker$plantColumn(int slot, boolean ceiling) {
        return -1;
    }

    /** Return the first local Y that needs a full read in the half-open column interval. */
    default int chunker$firstCandidate(int column, int start, int end, int first, int second, int contextual) {
        return start;
    }

    /** Return detached block and metadata planes, or null for an unsupported layout. */
    default byte[][] chunker$copyStates() {
        return null;
    }

    /** Compare with the current planes. A callback can invalidate a previously successful check. */
    default boolean chunker$matchesStates(byte[][] states) {
        return false;
    }

    // Return the first possible light source in section storage order, or 4096 at the end.
    default int chunker$nextSource(int index) {
        return index;
    }

    // The returned array is detached. A live comparison must include every active high ID plane.
    default byte[] chunker$sourceBytes() {
        return null;
    }

    default boolean chunker$matchesSources(byte[] snapshot, int start, int end) {
        return false;
    }

    // Scan in the decorator's Z order. Stop at any possible callback or extended ID.
    default int chunker$nextOreCandidate(int x, int y, int z, int end) {
        return z;
    }

    boolean chunker$mayContain(int id);

    default boolean chunker$mayContain(int id, int metadata) {
        return chunker$mayContain(id);
    }
}
