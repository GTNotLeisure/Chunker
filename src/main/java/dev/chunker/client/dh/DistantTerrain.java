package dev.chunker.client.dh;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import net.minecraft.client.multiplayer.WorldClient;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigValue;
import com.seibel.distanthorizons.core.config.eventHandlers.IgnoredDimensionCsvHandler;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.level.IDhClientLevel;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.objects.DataCorruptedException;
import com.seibel.distanthorizons.core.util.threading.ThreadPoolUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;

import dev.chunker.Chunker;
import dev.chunker.client.TerrainSink;
import dev.chunker.terrain.TerrainFrame;

public class DistantTerrain implements TerrainSink {

    private static final int MAX_SECTIONS = 24;
    private static final long MERGE_NANOS = TimeUnit.MILLISECONDS.toNanos(350);
    private final Map<Long, Batch> batches = new HashMap<>();
    private final WorldClient world;
    private final IDhClientLevel level;
    private final DistantColumns columns;
    private final IDhApiConfigValue<Integer> radius;
    private boolean closed;

    private DistantTerrain(WorldClient world, IDhClientLevel level) {
        this.world = world;
        this.level = level;
        this.columns = new DistantColumns(level.getLevelWrapper());
        this.radius = DhApi.Delayed.configs.graphics()
            .chunkRenderDistance();
    }

    public static DistantTerrain connect(WorldClient world) {
        var level = current(world);
        return level == null ? null : new DistantTerrain(world, level);
    }

    private static IDhClientLevel current(WorldClient world) {
        var proxy = DhApi.Delayed.worldProxy;
        var configs = DhApi.Delayed.configs;
        if (world == null || proxy == null || configs == null || !proxy.worldLoaded()) return null;
        try {
            if (proxy.getReadOnly() || !configs.graphics()
                .renderingEnabled()
                .getValue()) return null;
            if (!(proxy.getSinglePlayerLevel() instanceof ILevelWrapper wrapper)
                || wrapper.getWrappedMcObject() != world
                || !(wrapper.getDhLevel() instanceof IDhClientLevel level)
                || !level.isRendering()
                || IgnoredDimensionCsvHandler.INSTANCE.dimensionNameShouldBeIgnored(wrapper.getDimensionName()))
                return null;
            var executor = ThreadPoolUtil.getChunkToLodBuilderExecutor();
            return executor == null || executor.isShutdown() ? null : level;
        } catch (IllegalStateException unloading) {
            if (proxy.worldLoaded()) throw unloading;
            return null;
        }
    }

    /** Called each client tick, including idle ticks after the last terrain packet. */
    public boolean valid(WorldClient world) {
        if (closed || world != this.world || current(world) != level) return false;
        long now = System.nanoTime();
        boolean full = batches.size() >= MAX_SECTIONS;
        var iterator = batches.values()
            .iterator();
        while (iterator.hasNext()) {
            var batch = iterator.next();
            if (batch.due(now, full)) batch.flush(level);
            if (batch.pending() == 0) iterator.remove();
        }
        return true;
    }

    @Override
    public int distance() {
        return radius.getValue();
    }

    @Override
    public boolean includeLoaded() {
        // The native LIGHT pass can trail the first distant tiles by many seconds on new saves.
        return true;
    }

    @Override
    public boolean submit(TerrainFrame frame) {
        if (closed || frame.dimension() != world.provider.dimensionId) return false;
        int x = frame.pos()
            .x(),
            z = frame.pos()
                .z();
        // A DH leaf section holds 4 x 4 chunks. Group adjacent updates before compression and skylight baking.
        long key = DhSectionPos.encode(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, x >> 2, z >> 2);
        var batch = batches.get(key);
        if (batch == null && batches.size() >= MAX_SECTIONS) return false;
        if (batch == null) {
            batch = new Batch();
            batches.put(key, batch);
        }
        // A late population update can fill the next batch without blocking unrelated sections.
        if (batch.data == null) {
            batch.data = FullDataSourceV2.createEmpty(key);
            batch.created = System.nanoTime();
        }
        try {
            columns.write(batch.data, frame);
        } catch (DataCorruptedException | RuntimeException | LinkageError error) {
            batches.remove(key);
            batch.data.close();
            throw new IllegalStateException("Could not encode Distant Horizons terrain at " + frame.pos(), error);
        }
        batch.mask |= 1 << ((z & 3) * 4 + (x & 3));
        if (batch.mask == 0xFFFF && batch.available()) batch.flush(level);
        return true;
    }

    @Override
    public int pending() {
        int count = 0;
        for (var batch : batches.values()) count += batch.pending();
        return count;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            if (current(world) == level)
                for (var batch : batches.values()) if (batch.data != null && batch.available()) batch.flush(level);
        } finally {
            for (var batch : batches.values()) if (batch.data != null) batch.data.close();
            batches.clear();
        }
    }

    private static class Batch {

        private long created;
        private FullDataSourceV2 data;
        private int mask;
        private int writing;
        private CompletableFuture<Void> write;

        private boolean available() {
            return write == null || write.isDone();
        }

        private boolean due(long now, boolean full) {
            // Scattered save events rarely fill a leaf. Release their slots as soon as the queue fills.
            return data != null && available() && (full || mask == 0xFFFF || now - created >= MERGE_NANOS);
        }

        private int pending() {
            return Integer.bitCount(mask) + (available() ? 0 : writing);
        }

        private void flush(IDhClientLevel level) {
            // Serialize revisions for this key. An in-flight buffer belongs to DH until its callback runs.
            var submitted = data;
            write = level.getFullDataProvider()
                .updateDataSourceAsync(submitted)
                .whenComplete((ignored, error) -> {
                    submitted.close();
                    if (error != null) Chunker.LOG.warn("Distant Horizons terrain update failed", error);
                });
            data = null;
            writing = Integer.bitCount(mask);
            mask = 0;
        }
    }
}
