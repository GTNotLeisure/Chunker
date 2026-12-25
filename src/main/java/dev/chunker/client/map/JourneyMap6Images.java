package dev.chunker.client.map;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;

import net.minecraft.client.multiplayer.WorldClient;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;
import journeymap.client.cartography.render.NetherSurfaceRenderer;
import journeymap.client.cartography.render.SurfaceRenderer;
import journeymap.client.data.DataCache;
import journeymap.client.io.RegionImageHandler;
import journeymap.client.model.chunk.ChunkMD;
import journeymap.client.model.chunk.ChunkRenderContext;
import journeymap.client.model.map.MapType;
import journeymap.client.model.region.RegionCoord;
import journeymap.client.model.region.RegionImageSet;
import journeymap.client.texture.ComparableNativeImage;

public class JourneyMap6Images extends JourneyMapImages<RegionImageSet.Key, RegionImageSet> {

    private final MapType day;
    private final MapType night;
    private final ComparableNativeImage daylight = new ComparableNativeImage(16, 16);
    private final ComparableNativeImage moonlight = new ComparableNativeImage(16, 16);
    private final SurfaceRenderer renderer;
    private final Method render;
    private final Method imageFile;
    private final Method readImage;

    public JourneyMap6Images(WorldClient world, File directory, ExecutorService executor)
        throws ReflectiveOperationException {
        super(world, directory, executor, regions());
        day = MapType.day(dimension);
        night = MapType.night(dimension);
        // JM5 and JM6 publish these classes under identical names with incompatible method descriptors.
        // Resolve the JM6 signatures once per session and use its typed chunk and region models throughout.
        renderer = (dimension == -1 ? NetherSurfaceRenderer.class : SurfaceRenderer.class).getConstructor()
            .newInstance();
        render = SurfaceRenderer.class
            .getMethod("render", ComparableNativeImage.class, ComparableNativeImage.class, ChunkMD.class);
        imageFile = RegionImageHandler.class.getMethod("getRegionImageFile", RegionCoord.class, MapType.class);
        readImage = RegionImageHandler.class.getMethod("readRegionImage", File.class);
    }

    @SuppressWarnings("unchecked")
    private static ConcurrentMap<RegionImageSet.Key, RegionImageSet> regions() throws ReflectiveOperationException {
        var instance = (DataCache) DataCache.class.getField("INSTANCE")
            .get(null);
        ConcurrentMap<?, ?> regions = instance.getRegionImageSets()
            .asMap();
        return (ConcurrentMap<RegionImageSet.Key, RegionImageSet>) regions;
    }

    @Override
    protected boolean hasNight() {
        return dimension != -1;
    }

    @Override
    protected RegionImageSet.Key key(int regionX, int regionZ) {
        return RegionCoord.fromRegionPos(directory, regionX, regionZ, dimension)
            .getImageSetKey();
    }

    @Override
    protected RegionImageSet create(RegionImageSet.Key key) {
        return new RegionImageSet(key);
    }

    @Override
    protected BufferedImage read(ChunkPos region, RegionImageSet live, boolean nocturnal) {
        var layer = nocturnal ? night : day;
        if (live != null && live.updatedSince(layer, 0)) return live.getImage(layer);
        var coord = RegionCoord.fromRegionPos(directory, region.x(), region.z(), dimension);
        try {
            var file = imageFile.invoke(null, coord, layer);
            return (BufferedImage) readImage.invoke(null, file);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot read JourneyMap 6 region " + region, error);
        }
    }

    @Override
    protected BufferedImage image(RegionImageSet images, boolean nocturnal) {
        return images.getImage(nocturnal ? night : day);
    }

    @Override
    protected void draw(RegionImageSet images, ChunkPos pos, MapSurface surface, boolean writeDay, boolean writeNight) {
        var chunk = new ChunkMD(new SurfaceChunk(world(), pos, surface), true);
        var context = ChunkRenderContext.instance();
        context.begin(chunk);
        try {
            reset(daylight);
            if (hasNight()) reset(moonlight);
            if (!Boolean.TRUE.equals(render.invoke(renderer, daylight, hasNight() ? moonlight : null, chunk))) {
                throw new IllegalStateException("JourneyMap 6 could not render " + pos);
            }
            if (writeDay) {
                images.setChunkImage(chunk, day, daylight);
                ownership.remember(pos, false, daylight.getImage());
            }
            if (writeNight) {
                images.setChunkImage(chunk, night, moonlight);
                ownership.remember(pos, true, moonlight.getImage());
            }
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot render JourneyMap 6 surface " + pos, error);
        } finally {
            context.end();
        }
    }

    private static void reset(ComparableNativeImage tile) {
        var data = (DataBufferInt) tile.getImage()
            .getRaster()
            .getDataBuffer();
        Arrays.fill(data.getData(), 0);
        // The reused buffer belongs to a different position. JM6 normally compares against the destination tile.
        tile.setChanged(true);
    }

    @Override
    protected void finishUpdates(RegionImageSet images) {
        images.finishChunkUpdates();
    }

    @Override
    protected void beforeRemoval(RegionImageSet images) {
        // JM6 skips images younger than ten seconds on eviction and immediately clears their textures.
        images.writeToDisk(true);
    }

    @Override
    protected boolean retained(RegionImageSet images) {
        return images.getHolder(day)
            .getTexture()
            .isBound()
            || hasNight() && images.getHolder(night)
                .getTexture()
                .isBound()
            || images.updatedSince(MapType.topo(dimension), 0)
            || images.updatedSince(MapType.biome(dimension), 0);
    }
}
