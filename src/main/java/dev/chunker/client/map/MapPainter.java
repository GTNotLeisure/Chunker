package dev.chunker.client.map;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Arrays;

import net.minecraft.client.multiplayer.WorldClient;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;
import journeymap.client.cartography.ChunkPainter;
import journeymap.client.cartography.render.SurfaceRenderer;
import journeymap.client.model.BlockCoordIntPair;
import journeymap.client.model.ChunkMD;

public class MapPainter {

    private final WorldClient world;
    private final MapBlockAccess access = new MapBlockAccess();
    private final BufferedImage day = tile();
    private final BufferedImage night = tile();
    private final BufferedImage dayBuffer = tile();
    private final BufferedImage nightBuffer = tile();

    public MapPainter(WorldClient world) {
        this.world = world;
    }

    private static BufferedImage tile() {
        return new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
    }

    public BufferedImage day() {
        return day;
    }

    public BufferedImage night() {
        // In dimensions without a sky, JourneyMap writes its only (night-shaded) output into the day image.
        return world.provider.hasNoSky ? day : night;
    }

    public ChunkMD render(ChunkPos pos, MapSurface surface) {
        var chunk = access.begin(world, pos, surface);
        try {
            var sunlight = painter(dayBuffer, day);
            var moonlight = painter(nightBuffer, night);
            try {
                Renderer.INSTANCE.draw(sunlight, moonlight, chunk, access);
            } finally {
                sunlight.finishPainting();
                moonlight.finishPainting();
            }
            return chunk;
        } finally {
            access.end();
        }
    }

    private static ChunkPainter painter(BufferedImage buffer, BufferedImage target) {
        // Clear the target image before rendering so unresolved mod blocks cannot leave stale pixels from a previous
        // tile.
        var pixels = (DataBufferInt) target.getRaster()
            .getDataBuffer();
        Arrays.fill(pixels.getData(), ChunkPainter.COLOR_VOID);
        return new ChunkPainter(buffer, target.createGraphics());
    }

    private static class Renderer extends SurfaceRenderer {

        // Reuse a single instance because SurfaceRenderer registers its caches and removal listener in the constructor.
        private static final Renderer INSTANCE = new Renderer();
        private Integer[][] heights;

        private Renderer() {
            super("ChunkerSurface");
        }

        private void draw(ChunkPainter day, ChunkPainter night, ChunkMD chunk, MapBlockAccess access) {
            synchronized (chunkLock) {
                var key = chunk.getCoord();
                heights = chunkSurfaceHeights.getUnchecked(key);
                try {
                    if (!render(day, night, chunk))
                        throw new IllegalStateException("JourneyMap could not render " + key);
                    access.remember(heights);
                } finally {
                    heights = null;
                    // Clear cached heights and slopes after each draw so stale neighbor data is never reused across
                    // worlds or updates.
                    chunkSurfaceHeights.invalidateAll();
                    chunkSurfaceSlopes.invalidate(key);
                    columnPropertiesCache.invalidateAll();
                }
            }
        }

        @Override
        public Integer getSurfaceBlockHeight(ChunkMD chunk, int x, int z, HeightsCache cache) {
            Integer height = heights[x][z];
            if (height != null) return height;
            height = super.getSurfaceBlockHeight(chunk, x, z, cache);
            // A truncated column may end in open water without a seabed, so fall back to the water surface height.
            if (mapBathymetry && height == 0) height = getColumnProperty(PROP_WATER_HEIGHT, height, chunk, x, z);
            // Clamp to the lowest available layer in case a compressed column ends on a plant or non-shadow-casting
            // block.
            return heights[x][z] = Math.max(
                height,
                MapBlockAccess.current()
                    .minimumHeight(x, z));
        }

        @Override
        public int getSurfaceBlockHeight(ChunkMD chunk, int x, int z, BlockCoordIntPair offset, int fallback,
            HeightsCache cache) {
            x += offset.x;
            z += offset.z;
            if (((x | z) & ~15) == 0) return getSurfaceBlockHeight(chunk, x, z, cache);
            var access = MapBlockAccess.current();
            var neighbor = access.adjacent(x >> 4, z >> 4);
            if (neighbor == null) return access.adjacentHeight(x, z, fallback);
            var height = super.getSurfaceBlockHeight(neighbor, x & 15, z & 15, cache);
            return height == null ? fallback : height;
        }
    }
}
