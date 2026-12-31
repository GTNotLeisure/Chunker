package dev.chunker.integration;

import java.lang.ref.WeakReference;
import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import dev.chunker.server.ChunkAccess;

/**
 * A short-lived index of GregTech's ordered stone classifications. Only the result of matching a live
 * block and its metadata is reusable. A null classification is a valid result for an already placed ore.
 */
public class StoneLookup {

    public record Match(Block block, int metadata, Object type) {}

    private static final ThreadLocal<StoneLookup> LOCAL = ThreadLocal.withInitial(StoneLookup::new);
    private final Match[] entries = new Match[128];
    private WeakReference<World> owner = new WeakReference<>(null);
    private int dimension;
    private long tick;

    private StoneLookup() {}

    public static StoneLookup current(World world) {
        if (!ChunkAccess.generatingIn(world)) return null;
        var lookup = LOCAL.get();
        var time = world.getTotalWorldTime();
        if (lookup.owner.get() != world || lookup.dimension != world.provider.dimensionId || lookup.tick != time) {
            Arrays.fill(lookup.entries, null);
            if (lookup.owner.get() != world) lookup.owner = new WeakReference<>(world);
            lookup.dimension = world.provider.dimensionId;
            lookup.tick = time;
        }
        return lookup;
    }

    private int slot(Block block, int metadata) {
        return (System.identityHashCode(block) + metadata) & (entries.length - 1);
    }

    public Match find(Block block, int metadata) {
        var match = entries[slot(block, metadata)];
        return match != null && match.block == block && match.metadata == metadata ? match : null;
    }

    public void remember(Block block, int metadata, Object type) {
        entries[slot(block, metadata)] = new Match(block, metadata, type);
    }
}
