package dev.chunker.integration;

import dev.chunker.terrain.GenerationIndex;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

public class ChunkIndex extends Long2ObjectOpenHashMap<Object> implements GenerationIndex {

    private final int[] slots = new int[16 * 16];
    private int lastSlot;
    private boolean generating;

    @Override
    public void chunker$generating(boolean active) {
        generating = active;
    }

    @Override
    public Object get(long position) {
        // Only the live key can validate a hint after a removal or resize. Zero has a dedicated slot.
        int last = lastSlot & mask;
        return position != 0 && key[last] == position ? value[last] : lookup(position);
    }

    private Object lookup(long position) {
        if (position == 0) return containsNullKey ? value[n] : defRetValue;
        if (!generating) return super.get(position);
        int index = locate(position);
        if (index < 0) return defRetValue;
        lastSlot = index;
        return value[index];
    }

    @Override
    public boolean containsKey(long position) {
        if (!generating || position == 0) return super.containsKey(position);
        return locate(position) >= 0;
    }

    private int locate(long position) {
        // Only cache the table slot index; always verify the key in case entries moved or the table resized.
        int hint = ((int) (position >>> 32) & 15) << 4 | (int) position & 15;
        int index = slots[hint] & mask;
        return key[index] == position ? index : findSlot(position, hint);
    }

    private int findSlot(long position, int hint) {
        int index = (int) HashCommon.mix(position) & mask;
        while (key[index] != position) {
            if (key[index] == 0) return -1;
            index = (index + 1) & mask;
        }
        slots[hint] = index;
        return index;
    }
}
