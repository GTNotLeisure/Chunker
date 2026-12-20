package dev.chunker.integration;

import dev.chunker.terrain.GenerationIndex;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

public class ChunkIndex extends Long2ObjectOpenHashMap<Object> implements GenerationIndex {

    private final int[] slots = new int[16 * 16];
    private boolean generating;

    @Override
    public void chunker$generating(boolean active) {
        generating = active;
    }

    @Override
    public Object get(long position) {
        if (!generating || position == 0) return super.get(position);
        int index = locate(position);
        return index < 0 ? defRetValue : value[index];
    }

    @Override
    public boolean containsKey(long position) {
        if (!generating || position == 0) return super.containsKey(position);
        return locate(position) >= 0;
    }

    private int locate(long position) {
        // Only cache the table slot index; always verify the key in case entries moved or the table resized.
        int x = (int) position, z = (int) (position >>> 32);
        int hint = (z & 15) << 4 | x & 15;
        int index = slots[hint] & mask;
        if (key[index] == position) return index;
        index = (int) HashCommon.mix(position) & mask;
        while (key[index] != position) {
            if (key[index] == 0) return -1;
            index = (index + 1) & mask;
        }
        slots[hint] = index;
        return index;
    }
}
