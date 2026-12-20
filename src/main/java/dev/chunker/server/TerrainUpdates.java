package dev.chunker.server;

import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.event.terraingen.PopulateChunkEvent;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.event.world.ChunkDataEvent;
import net.minecraftforge.event.world.ChunkEvent;

import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import dev.chunker.area.ChunkPos;

public class TerrainUpdates {

    private final ChunkAccess access;
    private final ServerTerrain terrain;

    public TerrainUpdates(ChunkAccess access, ServerTerrain terrain) {
        this.access = access;
        this.terrain = terrain;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void placed(BlockEvent.PlaceEvent event) {
        mark(event.world, event.x >> 4, event.z >> 4);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void broken(BlockEvent.BreakEvent event) {
        mark(event.world, event.x >> 4, event.z >> 4);
    }

    @SubscribeEvent
    public void populating(PopulateChunkEvent.Pre event) {
        if (event.world instanceof WorldServer world && access.generating(world))
            terrain.preparePopulation(world, event.chunkX, event.chunkZ);
    }

    @SubscribeEvent
    public void populated(PopulateChunkEvent.Post event) {
        if (!(event.world instanceof WorldServer world) || !access.isOwnerThread() || !terrain.watching()) return;
        // Population is offset by 8 blocks into the chunk and can modify the 2x2 southeast area for both manual and
        // automatic jobs.
        for (int dz = 0; dz <= 1; dz++) {
            for (int dx = 0; dx <= 1; dx++) {
                terrain.refresh(world.provider.dimensionId, new ChunkPos(event.chunkX + dx, event.chunkZ + dz));
            }
        }
    }

    @SubscribeEvent
    public void saved(ChunkDataEvent.Save event) {
        // Modded structures can modify chunks outside the vanilla 2x2 population area.
        // Queue only the chunk coordinates here, since the Anvil loader has not finished writing the save yet.
        if (!(event.world instanceof WorldServer world) || !access.isOwnerThread() || !terrain.watching()) return;
        var chunk = event.getChunk();
        if (chunk.isTerrainPopulated && chunk.isModified)
            terrain.refresh(world.provider.dimensionId, new ChunkPos(chunk.xPosition, chunk.zPosition));
    }

    @SubscribeEvent
    public void loaded(ChunkEvent.Load event) {
        var chunk = event.getChunk();
        if (chunk.isTerrainPopulated) mark(event.world, chunk.xPosition, chunk.zPosition);
    }

    private void mark(World world, int x, int z) {
        if (world instanceof WorldServer && access.observingWorldChanges() && terrain.watching())
            terrain.refresh(world.provider.dimensionId, new ChunkPos(x, z));
    }
}
