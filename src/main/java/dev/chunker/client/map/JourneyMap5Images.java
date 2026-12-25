package dev.chunker.client.map;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.concurrent.ExecutorService;

import net.minecraft.client.multiplayer.WorldClient;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;
import journeymap.client.data.DataCache;
import journeymap.client.io.RegionImageHandler;
import journeymap.client.model.MapType;
import journeymap.client.model.RegionCoord;
import journeymap.client.model.RegionImageSet;

public class JourneyMap5Images extends JourneyMapImages<RegionImageSet.Key, RegionImageSet> {

    private final MapPainter painter;
    private final MapType day;
    private final MapType night;

    public JourneyMap5Images(WorldClient world, File directory, ExecutorService executor) {
        super(
            world,
            directory,
            executor,
            DataCache.instance()
                .getRegionImageSets()
                .asMap());
        painter = new MapPainter(world);
        day = MapType.day(dimension);
        night = MapType.night(dimension);
    }

    @Override
    protected RegionImageSet.Key key(int regionX, int regionZ) {
        return RegionImageSet.Key.from(RegionCoord.fromRegionPos(directory, regionX, regionZ, dimension));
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
        var file = RegionImageHandler.getRegionImageFile(coord, layer, false);
        return RegionImageHandler.readRegionImage(file, true);
    }

    @Override
    protected BufferedImage image(RegionImageSet images, boolean nocturnal) {
        return images.getImage(nocturnal ? night : day);
    }

    @Override
    protected void draw(RegionImageSet images, ChunkPos pos, MapSurface surface, boolean writeDay, boolean writeNight) {
        var chunk = painter.render(pos, surface);
        if (writeDay) {
            images.setChunkImage(chunk, day, painter.day());
            ownership.remember(pos, false, painter.day());
        }
        if (writeNight) {
            images.setChunkImage(chunk, night, painter.night());
            ownership.remember(pos, true, painter.night());
        }
    }

    @Override
    protected void finishUpdates(RegionImageSet images) {
        images.finishChunkUpdates();
    }

    @Override
    protected boolean retained(RegionImageSet images) {
        return images.getHolder(day)
            .getTexture()
            .isBound()
            || images.getHolder(night)
                .getTexture()
                .isBound()
            || images.updatedSince(MapType.topo(dimension), 0);
    }
}
