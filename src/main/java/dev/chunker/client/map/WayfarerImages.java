package dev.chunker.client.map;

import java.util.BitSet;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.IBlockAccess;

import WayFarMap.client.map.ChunkScanner;
import WayFarMap.client.map.MapDimension;
import WayFarMap.client.map.MapManager;
import WayFarMap.client.map.MapRegion;
import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;

public class WayfarerImages implements MapImages {

    private static final ThreadLocal<IBlockAccess> COLORS = new ThreadLocal<>();
    private final WorldClient world;
    private final MapDimension surface;
    private final MapDimension biomes;
    private final MapOwnership ownership;

    private WayfarerImages(WorldClient world, MapDimension surface, MapDimension biomes) {
        this.world = world;
        this.surface = surface;
        this.biomes = biomes;
        ownership = new MapOwnership(
            surface.getDirectory()
                .toPath()
                .resolve("chunker"));
    }

    public static WayfarerImages connect(Minecraft game) {
        var surface = MapManager.INSTANCE.getSurfaceMap();
        var biomes = MapManager.INSTANCE.getBiomeMap();
        if (game.theWorld == null || surface == null
            || biomes == null
            || game.theWorld.provider.dimensionId != surface.dimensionId
            || surface.dimensionId != biomes.dimensionId) return null;
        return new WayfarerImages(game.theWorld, surface, biomes);
    }

    public static IBlockAccess colors(IBlockAccess original) {
        var access = COLORS.get();
        return access == null ? original : access;
    }

    @Override
    public boolean active(Minecraft game) {
        return game.theWorld == world && world.provider.dimensionId == surface.dimensionId
            && MapManager.INSTANCE.getSurfaceMap() == surface
            && MapManager.INSTANCE.getBiomeMap() == biomes;
    }

    @Override
    public boolean ready(ChunkPos pos) {
        int rx = pos.x() >> 5, rz = pos.z() >> 5;
        // Start all native background reads in parallel. The surface also prepares the plantless layer.
        boolean surfaceReady = surface.prepareRegion(rx, rz);
        boolean biomesReady = biomes.prepareRegion(rx, rz);
        return surfaceReady && biomesReady;
    }

    @Override
    public BitSet missing(ChunkPos region, BitSet saved) {
        var wanted = (BitSet) saved.clone();
        var image = surface.requestRegion(region.x(), region.z());
        if (image == null) return wanted;
        for (int i = saved.nextSetBit(0); i >= 0; i = saved.nextSetBit(i + 1)) {
            if (mapped(image, i & 31, i >> 5)) wanted.clear(i);
        }
        return wanted;
    }

    private static boolean mapped(MapRegion image, int x, int z) {
        return image.getChunkTime(x, z) != 0 || image.hasPixels(x, z);
    }

    @Override
    public boolean paint(ChunkPos pos, MapSurface tile, boolean overwrite, boolean refresh) {
        int x = pos.x() & 31, z = pos.z() & 31;
        var image = surface.getRegion(pos.x() >> 5, pos.z() >> 5, true);
        if (!overwrite && mapped(image, x, z)) {
            if (!refresh || !image.isFromTeammate(x, z) || !ownership.mayRefresh(pos, false, image.getChunkTime(x, z)))
                return false;
        }
        var chunk = new SurfaceChunk(world, pos, tile);
        COLORS.set(chunk.access());
        try {
            ChunkScanner.scan(world, chunk, surface, -1, biomes);
        } finally {
            COLORS.remove();
        }
        // Mark server tiles as remote so Wayfarer never uploads them as the player's own exploration.
        // A native redraw changes the timestamp or clears the remote flag, yielding ownership to Wayfarer.
        long time = System.currentTimeMillis();
        image.setChunkTime(x, z, time, true);
        ownership.remember(pos, false, time);
        return true;
    }

    @Override
    public void finish() {
        ownership.flush();
    }
}
