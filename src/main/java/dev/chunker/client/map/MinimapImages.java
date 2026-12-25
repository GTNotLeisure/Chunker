package dev.chunker.client.map;

import java.util.BitSet;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.block.Block;
import net.minecraft.block.material.MapColor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.World;

import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.MapSurface;
import dev.chunker.terrain.TerrainFrame;
import xaero.common.XaeroMinimapSession;
import xaero.common.minimap.region.MinimapChunk;
import xaero.common.minimap.region.MinimapTile;
import xaero.minimap.XaeroMinimap;

public class MinimapImages implements MapImages {

    private static volatile MinimapImages current;
    private static final int RADIUS = 48;
    private final WorldClient world;
    private final XaeroMinimapSession session;
    private final int centerX;
    private final int centerZ;
    private final ConcurrentHashMap<Long, Pixels> tiles = new ConcurrentHashMap<>();

    private record Pixels(int[] colors, byte[] heights, boolean overwrite) {}

    private MinimapImages(Minecraft game, XaeroMinimapSession session) {
        world = game.theWorld;
        this.session = session;
        centerX = game.thePlayer.chunkCoordX;
        centerZ = game.thePlayer.chunkCoordZ;
    }

    private static boolean standalone() {
        var minimap = XaeroMinimap.instance;
        return minimap != null && !minimap.getSupportMods()
            .shouldUseWorldMapChunks();
    }

    public static MinimapImages connect(Minecraft game) {
        var session = XaeroMinimapSession.getCurrentSession();
        if (session == null || !standalone()) return null;
        return current = new MinimapImages(game, session);
    }

    @Override
    public boolean active(Minecraft game) {
        return game.theWorld == world && game.thePlayer != null
            && session == XaeroMinimapSession.getCurrentSession()
            && standalone()
            && Math.abs(centerX - game.thePlayer.chunkCoordX) <= RADIUS / 2
            && Math.abs(centerZ - game.thePlayer.chunkCoordZ) <= RADIUS / 2;
    }

    @Override
    public void close() {
        if (current == this) current = null;
    }

    private boolean nearby(int x, int z) {
        return Math.abs(x - centerX) <= RADIUS && Math.abs(z - centerZ) <= RADIUS;
    }

    @Override
    public BitSet wanted(ChunkPos region, BitSet saved, boolean overwrite) {
        var result = new BitSet();
        int dx = (region.x() << 5) - centerX;
        int dz = (region.z() << 5) - centerZ;
        if (dx > RADIUS || dz > RADIUS || dx + 31 < -RADIUS || dz + 31 < -RADIUS) return result;
        for (int i = saved.nextSetBit(0); i >= 0; i = saved.nextSetBit(i + 1)) {
            int x = (region.x() << 5) + (i & 31);
            int z = (region.z() << 5) + (i >> 5);
            if (nearby(x, z) && (overwrite || !tiles.containsKey(ChunkPos.key(x, z)))) result.set(i);
        }
        return result;
    }

    @Override
    public boolean paint(ChunkPos pos, MapSurface surface, boolean overwrite, boolean refresh) {
        if (!nearby(pos.x(), pos.z())) return false;
        int[] colors = new int[TerrainFrame.COLUMNS];
        byte[] heights = new byte[TerrainFrame.COLUMNS];
        for (int i = 0; i < colors.length; i++) {
            int y = surface.height(i);
            heights[i] = (byte) y;
            int shade = i < 16 ? 1 : Integer.compare(y, surface.height(i - 16)) + 1;
            for (var layer : surface.layers()) {
                if (layer == null || layer[i] == 0) break;
                long state = layer[i] >>> 24;
                var block = Block.getBlockById(TerrainFrame.id(state));
                if (block == null) continue;
                var color = block.getMapColor(TerrainFrame.meta(state));
                if (color == null || color == MapColor.airColor) continue;
                colors[i] = color.func_151643_b(shade);
                break;
            }
        }
        tiles.put(pos.key(), new Pixels(colors, heights, overwrite));
        return true;
    }

    /** Called by Xaero's writer after its local scan, before buffer upload. */
    public static void fill(World world, MinimapChunk chunk, int x, int z, int levels, boolean surface) {
        var active = current;
        var existing = chunk.getTile(x, z);
        var pixels = surface && active != null && active.world == world
            ? active.tiles.get(ChunkPos.key(chunk.getX() * 4 + x, chunk.getZ() * 4 + z))
            : null;
        if (existing instanceof Imported tile) {
            if (tile.pixels == pixels && tile.levels == levels) return;
        } else if (pixels == null || existing != null && !pixels.overwrite()) return;
        if (pixels == null) chunk.setTile(x, z, null);
        else {
            var tile = new Imported(chunk.getX() * 4 + x, chunk.getZ() * 4 + z, pixels, levels);
            chunk.setTile(x, z, tile);
            chunk.setHasSomething(true);
        }
        chunk.setChanged(true);
    }

    private static class Imported extends MinimapTile {

        private final Pixels pixels;
        private final int levels;

        private Imported(int chunkX, int chunkZ, Pixels pixels, int levels) {
            super(XaeroMinimap.instance.getSettings(), chunkX, chunkZ, null);
            this.pixels = pixels;
            this.levels = levels;
            caveLevel = -1;
            setHasSomething(true);
            // Let the next successful local scan take precedence as soon as the chunk loads.
            setSuccess(pixels.overwrite());
            for (int i = 0; i < pixels.colors().length; i++) {
                int x = i & 15, z = i >> 4;
                int rgb = pixels.colors()[i];
                setHeight(x, z, pixels.heights()[i] & 255);
                for (int l = 0; l < levels; l++) {
                    int light = 16 - 2 * l;
                    setRGB(
                        l,
                        x,
                        z,
                        (rgb >> 16 & 255) * light >> 4,
                        (rgb >> 8 & 255) * light >> 4,
                        (rgb & 255) * light >> 4);
                }
            }
        }

        @Override
        public void recycle() {
            // Keep imported tiles out of Xaero's pool of locally scanned tiles.
        }
    }
}
