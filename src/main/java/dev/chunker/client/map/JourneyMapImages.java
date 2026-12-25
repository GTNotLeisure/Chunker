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
import dev.chunker.core.Mixins;
import dev.chunker.terrain.MapSurface;
import dev.chunker.terrain.TerrainFrame;
import journeymap.client.JourneymapClient;
import journeymap.client.io.FileHandler;
import journeymap.client.task.multi.TaskController;

public abstract class JourneyMapImages<K, R> implements MapImages {

    private static final int MAX_IMPORTED_REGIONS = 8;
    private final WorldClient world;
    protected final File directory;
    protected final int dimension;
    private final String worldId;
    protected final MapOwnership ownership;
    private final int[] pixels = new int[TerrainFrame.COLUMNS];
    private final ExecutorService executor;
    private final ConcurrentMap<K, R> cache;
    private final LinkedHashMap<K, R> imported = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<R> changed = Collections.newSetFromMap(new IdentityHashMap<>());

    protected JourneyMapImages(WorldClient world, File directory, ExecutorService executor, ConcurrentMap<K, R> cache) {
        this.world = world;
        this.dimension = world.provider.dimensionId;
        this.directory = directory;
        ownership = new MapOwnership(
            directory.toPath()
                .resolve("chunker")
                .resolve("DIM" + world.provider.dimensionId));
        worldId = JourneymapClient.getInstance()
            .getCurrentWorldId();
        this.executor = executor;
        this.cache = cache;
    }

    public static JourneyMapImages<?, ?> connect(Minecraft game) throws ReflectiveOperationException {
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
        return Mixins.isJourneyMap6() ? new JourneyMap6Images(game.theWorld, directory, executor)
            : new JourneyMap5Images(game.theWorld, directory, executor);
    }

    @Override
    public boolean active(Minecraft game) {
        return game.theWorld == world && world.provider.dimensionId == dimension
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
    @Override
    public ExecutorService executor() {
        return executor;
    }

    public WorldClient world() {
        return world;
    }

    @Override
    public BitSet missing(ChunkPos region, BitSet saved) {
        var result = (BitSet) saved.clone();
        if (result.isEmpty()) return result;
        var live = cache.get(key(region.x(), region.z()));
        var daylight = read(region, live, false);
        if (!valid(daylight)) return result;
        var moonlight = hasNight() ? read(region, live, true) : daylight;
        if (!valid(moonlight)) return result;
        for (int index = saved.nextSetBit(0); index >= 0; index = saved.nextSetBit(index + 1)) {
            int x = (index & 31) << 4;
            int z = (index >> 5) << 4;
            if (painted(daylight, x, z) && painted(moonlight, x, z)) result.clear(index);
        }
        return result;
    }

    private static boolean valid(BufferedImage image) {
        return image != null && image.getWidth() == 512 && image.getHeight() == 512;
    }

    protected boolean hasNight() {
        return true;
    }

    protected abstract K key(int regionX, int regionZ);

    protected abstract R create(K key);

    protected abstract BufferedImage read(ChunkPos region, R live, boolean night);

    protected abstract BufferedImage image(R images, boolean night);

    protected abstract void draw(R images, ChunkPos pos, MapSurface surface, boolean writeDay, boolean writeNight);

    protected abstract void finishUpdates(R images);

    protected abstract boolean retained(R images);

    protected void beforeRemoval(R images) {
        // JM5 saves all dirty layers in its synchronous cache removal listener.
    }

    private boolean painted(BufferedImage image, int x, int z) {
        if ((image.getRGB(x, z) >>> 24) != 0) return true;
        image.getRGB(x, z, 16, 16, pixels, 0, 16);
        for (int pixel : pixels) if ((pixel >>> 24) != 0) return true;
        return false;
    }

    @Override
    public boolean paint(ChunkPos pos, MapSurface surface, boolean overwrite, boolean refresh) {
        var images = region(key(pos.x() >> 5, pos.z() >> 5));
        int x = (pos.x() & 31) << 4;
        int z = (pos.z() & 31) << 4;
        var daylight = image(images, false);
        var moonlight = hasNight() ? image(images, true) : null;
        boolean writeDay = overwrite || !painted(daylight, x, z)
            || refresh && ownership.mayRefresh(pos, false, daylight, x, z);
        boolean writeNight = moonlight != null
            && (overwrite || !painted(moonlight, x, z) || refresh && ownership.mayRefresh(pos, true, moonlight, x, z));
        if (!writeDay && !writeNight) return false;
        draw(images, pos, surface, writeDay, writeNight);
        changed.add(images);
        return true;
    }

    private R region(K key) {
        var current = cache.get(key);
        var tracked = imported.get(key);
        if (tracked != null && tracked != current) imported.remove(key);
        if (current != null) return current;
        var created = create(key);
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
        if (changed.remove(images)) finishUpdates(images);
        // Keep regions that are currently displayed or updated by JourneyMap itself under JourneyMap's own cache
        // management.
        if (retained(images)) return;
        beforeRemoval(images);
        cache.remove(key, images);
    }

    @Override
    public void finish() {
        for (var images : changed) finishUpdates(images);
        changed.clear();
        ownership.flush();
    }
}
