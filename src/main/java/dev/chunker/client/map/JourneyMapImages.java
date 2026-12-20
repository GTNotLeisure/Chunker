package dev.chunker.client.map;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;
import dev.chunker.terrain.TerrainFrame;
import journeymap.client.JourneymapClient;
import journeymap.client.data.DataCache;
import journeymap.client.io.FileHandler;
import journeymap.client.io.RegionImageHandler;
import journeymap.client.model.MapType;
import journeymap.client.model.RegionCoord;
import journeymap.client.model.RegionImageSet;
import journeymap.client.task.multi.TaskController;

public class JourneyMapImages {

    private static final int MAX_IMPORTED_REGIONS = 8;
    private final WorldClient world;
    private final File directory;
    private final String worldId;
    private final MapOwnership ownership;
    private final MapPainter painter;
    private final int[] pixels = new int[TerrainFrame.COLUMNS];
    private final ExecutorService executor;
    private final MapType day;
    private final MapType night;
    private final ConcurrentMap<RegionImageSet.Key, RegionImageSet> cache;
    private final LinkedHashMap<RegionImageSet.Key, RegionImageSet> imported = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<RegionImageSet> changed = Collections.newSetFromMap(new IdentityHashMap<>());

    private JourneyMapImages(WorldClient world, File directory, ExecutorService executor) {
        this.world = world;
        painter = new MapPainter(world);
        this.directory = directory;
        ownership = new MapOwnership(
            directory.toPath()
                .resolve("chunker")
                .resolve("DIM" + world.provider.dimensionId));
        worldId = JourneymapClient.getInstance()
            .getCurrentWorldId();
        this.executor = executor;
        day = MapType.day(world.provider.dimensionId);
        night = MapType.night(world.provider.dimensionId);
        cache = DataCache.instance()
            .getRegionImageSets()
            .asMap();
    }

    public static JourneyMapImages connect(Minecraft game) throws ReflectiveOperationException {
        var client = JourneymapClient.getInstance();
        if (game.theWorld == null || client == null || !client.isMapping()) return null;
        var directory = FileHandler.getJMWorldDir(game);
        if (directory == null) return null;
        var controllerField = JourneymapClient.class.getDeclaredField("multithreadTaskController");
        controllerField.setAccessible(true);
        var controller = controllerField.get(client);
        if (controller == null) return null;
        var executorField = TaskController.class.getDeclaredField("taskExecutor");
        executorField.setAccessible(true);
        var executor = (ExecutorService) executorField.get(controller);
        if (executor == null || executor.isShutdown()) return null;
        return new JourneyMapImages(game.theWorld, directory, executor);
    }

    public boolean active(Minecraft game) {
        return game.theWorld == world && world.provider.dimensionId == day.dimension
            && !executor.isShutdown()
            && JourneymapClient.getInstance()
                .isMapping()
            && Objects.equals(
                worldId,
                JourneymapClient.getInstance()
                    .getCurrentWorldId());
    }

    /**
     * Returns JourneyMap's task executor so all image reads and writes are serialized with
     * JourneyMap's own mapping tasks.
     */
    public ExecutorService executor() {
        return executor;
    }

    public WorldClient world() {
        return world;
    }

    public BitSet missing(ChunkPos region, BitSet saved) {
        var result = (BitSet) saved.clone();
        if (result.isEmpty()) return result;
        var coord = RegionCoord.fromRegionPos(directory, region.x(), region.z(), day.dimension);
        var live = cache.get(RegionImageSet.Key.from(coord));
        var daylight = read(live, coord, day);
        if (daylight == null) return result;
        var moonlight = read(live, coord, night);
        if (moonlight == null) return result;
        for (int index = saved.nextSetBit(0); index >= 0; index = saved.nextSetBit(index + 1)) {
            int x = (index & 31) << 4;
            int z = (index >> 5) << 4;
            if (painted(daylight, x, z) && painted(moonlight, x, z)) result.clear(index);
        }
        return result;
    }

    private static BufferedImage read(RegionImageSet live, RegionCoord coord, MapType layer) {
        // Prefer in-memory pending edits when available; reading unloaded regions from disk avoids allocating permanent
        // textures.
        if (live != null && live.updatedSince(layer, 0)) return live.getImage(layer);
        var file = RegionImageHandler.getRegionImageFile(coord, layer, false);
        var image = RegionImageHandler.readRegionImage(file, true);
        return image != null && image.getWidth() == 512 && image.getHeight() == 512 ? image : null;
    }

    private boolean painted(BufferedImage image, int x, int z) {
        if ((image.getRGB(x, z) >>> 24) != 0) return true;
        image.getRGB(x, z, 16, 16, pixels, 0, 16);
        for (int pixel : pixels) if ((pixel >>> 24) != 0) return true;
        return false;
    }

    public boolean paint(ChunkPos pos, MapSurface surface, boolean overwrite, boolean refresh) {
        var coord = RegionCoord.fromChunkPos(directory, day, pos.x(), pos.z());
        var images = region(RegionImageSet.Key.from(coord));
        int x = coord.getXOffset(pos.x());
        int z = coord.getZOffset(pos.z());
        var daylight = images.getImage(day);
        var moonlight = images.getImage(night);
        boolean writeDay = overwrite || !painted(daylight, x, z)
            || refresh && ownership.mayRefresh(pos, false, daylight, x, z);
        boolean writeNight = overwrite || !painted(moonlight, x, z)
            || refresh && ownership.mayRefresh(pos, true, moonlight, x, z);
        if (!writeDay && !writeNight) return false;
        var chunk = painter.render(pos, surface);
        if (writeDay) {
            images.setChunkImage(chunk, day, painter.day());
            ownership.remember(pos, false, painter.day());
        }
        if (writeNight) {
            images.setChunkImage(chunk, night, painter.night());
            ownership.remember(pos, true, painter.night());
        }
        changed.add(images);
        return true;
    }

    private RegionImageSet region(RegionImageSet.Key key) {
        var current = cache.get(key);
        var tracked = imported.get(key);
        if (tracked != null && tracked != current) imported.remove(key);
        if (current != null) return current;
        var created = new RegionImageSet(key);
        var existing = cache.putIfAbsent(key, created);
        if (existing != null) return existing;
        imported.put(key, created);
        if (imported.size() > MAX_IMPORTED_REGIONS) releaseOldest();
        return created;
    }

    private void releaseOldest() {
        var entries = imported.entrySet()
            .iterator();
        var oldest = entries.next();
        var key = oldest.getKey();
        var images = oldest.getValue();
        entries.remove();
        if (cache.get(key) != images) return;
        if (changed.remove(images)) images.finishChunkUpdates();
        // Keep regions that are currently displayed or updated by JourneyMap itself under JourneyMap's own cache
        // management.
        if (images.getHolder(day)
            .getTexture()
            .isBound()
            || images.getHolder(night)
                .getTexture()
                .isBound()
            || images.updatedSince(MapType.topo(day.dimension), 0)) return;
        // Removing the entry triggers JourneyMap's removal listener, which saves dirty images before freeing their
        // textures.
        cache.remove(key, images);
    }

    public void finish() {
        for (var images : changed) images.finishChunkUpdates();
        changed.clear();
        ownership.flush();
    }
}
