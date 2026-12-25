package dev.chunker.client.map;

import java.util.BitSet;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.biome.BiomeGenBase;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;
import dev.chunker.terrain.TerrainFrame;
import xaero.map.BlockPos;
import xaero.map.MapProcessor;
import xaero.map.WorldMap;
import xaero.map.WorldMapSession;
import xaero.map.biome.BiomeInfoSupplier;
import xaero.map.misc.Misc;
import xaero.map.region.MapBlock;
import xaero.map.region.MapRegion;
import xaero.map.region.MapTile;
import xaero.map.region.MapTileChunk;
import xaero.map.region.OverlayBuilder;

public class XaeroImages implements MapImages {

    private static final int LOADED = 2;
    private static final int CACHED = 4;
    private static final BiomeInfoSupplier TINT = (cache, world, state, block, meta, pos, color, biome) -> cache
        .getOverlayBiomeColour(world, block, meta, state, pos, color, biome);
    private final WorldClient world;
    private final MapProcessor processor;
    private final String worldId;
    private final String dimension;
    private final String multiworld;
    private final MapOwnership ownership;
    private final OverlayBuilder overlays;
    private final BlockPos cursor = new BlockPos();
    private final int[] color = new int[3];

    private XaeroImages(MapProcessor processor) {
        this.processor = processor;
        world = processor.getWorld();
        worldId = processor.getCurrentWorldId();
        dimension = processor.getCurrentDimId();
        multiworld = processor.getCurrentMWId();
        ownership = new MapOwnership(
            processor.getMapSaveLoad()
                .getMWSubFolder(worldId, dimension, multiworld)
                .resolve("chunker"));
        overlays = new OverlayBuilder(processor.getOverlayManager());
    }

    public static XaeroImages connect(Minecraft game) {
        var current = current(game);
        return current == null ? null : new XaeroImages(current);
    }

    private static MapProcessor current(Minecraft game) {
        var session = WorldMapSession.getCurrentSession();
        if (game.theWorld == null || session == null || !session.isUsable() || !WorldMap.settings.loadChunks)
            return null;
        var map = session.getMapProcessor();
        if (map.getWorld() != game.theWorld || map.isWaitingForWorldUpdate()
            || !map.isCurrentMultiworldWritable()
            || map.getCurrentWorldId() == null
            || map.getCurrentDimId() == null
            || !map.caveStartIsDetermined()
            || map.getCaveStart() >= 0
            || !map.getMapSaveLoad()
                .isRegionDetectionComplete())
            return null;
        return map;
    }

    @Override
    public boolean active(Minecraft game) {
        return game.theWorld == world && current(game) == processor
            && processor.isEqual(worldId, dimension, multiworld);
    }

    @Override
    public boolean ready(ChunkPos pos) {
        // Respect Xaero's writer lock order and let its IO thread resolve existing tiles before accepting a write.
        synchronized (processor.renderThreadPauseSync) {
            if (processor.isWritingPaused() || processor.isWaitingForWorldUpdate()) return false;
            var region = processor.getMapRegion(pos.x() >> 5, pos.z() >> 5, true);
            synchronized (region.writerThreadPauseSync) {
                if (region.isWritingPaused()) return false;
                synchronized (region) {
                    if (region.isResting() && region.getLoadState() == LOADED) return true;
                    if (region.isResting() && !region.reloadHasBeenRequested()
                        && (region.getLoadState() == 0 || region.getLoadState() == CACHED)) {
                        region.setBeingWritten(true);
                        processor.getMapSaveLoad()
                            .requestLoad(region, "Chunker");
                    }
                    // Some regions need another native cache pass before the requested tiles become writable.
                    if (processor instanceof MapWakeup reader) reader.chunker$wakeReader();
                    return false;
                }
            }
        }
    }

    @Override
    public BitSet missing(ChunkPos pos, BitSet saved) {
        var region = processor.getMapRegion(pos.x(), pos.z(), false);
        if (region == null) return saved;
        synchronized (region.writerThreadPauseSync) {
            synchronized (region) {
                if (!writable(region)) return saved;
                var missing = (BitSet) saved.clone();
                for (int i = saved.nextSetBit(0); i >= 0; i = saved.nextSetBit(i + 1)) {
                    int x = i & 31, z = i >> 5;
                    var group = region.getChunk(x >> 2, z >> 2);
                    if (group != null && group.getTile(x & 3, z & 3) != null) missing.clear(i);
                }
                return missing;
            }
        }
    }

    private static boolean writable(MapRegion region) {
        return region.getLoadState() == LOADED && region.isResting() && !region.isWritingPaused();
    }

    @Override
    public boolean paint(ChunkPos pos, MapSurface surface, boolean overwrite, boolean refresh) {
        synchronized (processor.renderThreadPauseSync) {
            if (processor.isWritingPaused() || processor.isWaitingForWorldUpdate()
                || !processor.isEqual(worldId, dimension, multiworld)) return false;
            var region = processor.getMapRegion(pos.x() >> 5, pos.z() >> 5, false);
            if (region == null) return false;
            synchronized (region.writerThreadPauseSync) {
                int x = pos.x() >> 2 & 7, z = pos.z() >> 2 & 7;
                MapTileChunk group;
                synchronized (region) {
                    if (!writable(region)) return false;
                    group = region.getChunk(x, z);
                    if (group != null && group.getLoadState() != LOADED) return false;
                }
                var previous = group == null ? null : group.getTile(pos.x() & 3, pos.z() & 3);
                if (previous != null && !overwrite
                    && (!refresh || !WorldMap.settings.updateChunks
                        || !ownership.mayRefresh(pos, false, fingerprint(previous))))
                    return false;
                var tile = render(pos, surface);
                synchronized (region) {
                    region.setBeingWritten(true);
                    region.registerVisit();
                    if (region.getPixelResultBuffer() == null) region.restoreBufferUpdateObjects();
                    if (group == null) {
                        group = new MapTileChunk(region, pos.x() >> 2, pos.z() >> 2);
                        group.setLoadState((byte) LOADED);
                        region.setChunk(x, z, group);
                    }
                    group.setTile(pos.x() & 3, pos.z() & 3, tile);
                    // Coalesce all changes in this 4x4 group into one native texture upload on Xaero's render pass.
                    group.setToUpdateBuffers(true);
                }
                if (previous != null) processor.getTilePool()
                    .addToPool(previous);
                ownership.remember(pos, false, fingerprint(tile));
                return true;
            }
        }
    }

    private MapTile render(ChunkPos pos, MapSurface surface) {
        var tile = processor.getTilePool()
            .get(processor.getCurrentDimension(), pos.x(), pos.z());
        var registry = BiomeGenBase.getBiomeGenArray();
        for (int i = 0; i < TerrainFrame.COLUMNS; i++) {
            int x = i & 15, z = i >> 4;
            var pixel = tile.getBlock(x, z);
            if (pixel == null) {
                pixel = new MapBlock();
                tile.setBlock(x, z, pixel);
            }
            int biome = surface.biome(i);
            if (biome >= registry.length || registry[biome] == null) biome = BiomeGenBase.plains.biomeID;
            sample(pixel, surface, i, (pos.x() << 4) + x, (pos.z() << 4) + z, biome);
        }
        tile.setWrittenOnce(true);
        tile.setLoaded(true);
        return tile;
    }

    // Work directly on compressed runs so water depth and biome tints do not require a live world chunk.
    private void sample(MapBlock pixel, MapSurface surface, int index, int x, int z, int biome) {
        var writer = processor.getMapWriter();
        var colors = writer.getColorTypeCache();
        pixel.prepareForWriting();
        // A pooled cave pixel may have no opaque replacement in an all-water or empty column.
        pixel.setCaveBlock(false);
        overlays.startBuilding();
        for (var layer : surface.layers()) {
            if (layer == null || layer[index] == 0) break;
            long run = layer[index];
            long state = run >>> 24;
            int id = TerrainFrame.id(state), meta = TerrainFrame.meta(state) & 15;
            var block = Block.getBlockById(id);
            int nativeState = Misc.getStateId(id, meta);
            if (block == null || writer.isInvisible(world, block, meta, nativeState, WorldMap.settings.flowers))
                continue;
            int top = TerrainFrame.maxY(run);
            byte light = (byte) (run & 15);
            cursor.setPos(x, top, z);
            int opacity = block.getLightOpacity();
            if (writer.shouldOverlay(block, opacity)) {
                int depth = top - TerrainFrame.minY(run) + 1;
                overlays
                    .build(nativeState, color, opacity * depth, light, world, processor, cursor, biome, colors, TINT);
            } else {
                colors.getBlockBiomeColour(world, block, meta, nativeState, cursor, color, biome);
                pixel.write(nativeState, top, color, light, writer.isGlowing(block), false);
                break;
            }
        }
        overlays.finishBuilding(pixel);
        pixel.setBiome(biome);
    }

    private static long fingerprint(MapTile tile) {
        // Hash only values Xaero serializes. It normalizes grass and water states and omits unused custom tints.
        long hash = 0xcbf29ce484222325L;
        for (int x = 0; x < 16; x++) {
            for (var block : tile.getBlockColumn(x)) {
                if (!block.isGrass()) hash = (hash ^ block.getState()) * 0x100000001b3L;
                hash = (hash ^ block.getParametres()) * 0x100000001b3L;
                hash = (hash ^ block.getBiome()) * 0x100000001b3L;
                if (block.getColourType() == 3) hash = (hash ^ block.getCustomColour()) * 0x100000001b3L;
                if (block.getOverlays() == null) continue;
                for (var overlay : block.getOverlays()) {
                    if (!overlay.isWater()) hash = (hash ^ overlay.getState()) * 0x100000001b3L;
                    hash = (hash ^ overlay.getParametres()) * 0x100000001b3L;
                    if (overlay.getOpacity() > 1) hash = (hash ^ overlay.getOpacity()) * 0x100000001b3L;
                    if (overlay.getColourType() == 2) hash = (hash ^ overlay.getCustomColour()) * 0x100000001b3L;
                }
            }
        }
        return hash;
    }

    @Override
    public void finish() {
        ownership.flush();
    }
}
