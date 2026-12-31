package dev.chunker.server;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.event.world.ChunkDataEvent;
import net.minecraftforge.event.world.WorldEvent;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent.Phase;
import cpw.mods.fml.common.gameevent.TickEvent.ServerTickEvent;
import dev.chunker.area.ChunkPos;
import dev.chunker.command.ChunkerCommand;
import dev.chunker.config.Settings;
import dev.chunker.network.PanelNetwork;
import dev.chunker.network.TerrainNetwork;
import dev.chunker.task.GenerationService;
import dev.chunker.terrain.PreviewSources;

public class ChunkerServer implements AutoCloseable {

    private final MinecraftServer server;
    private final File config;
    private final ChunkAccess access = new ChunkAccess();
    private final TickBudget budget = new TickBudget();
    private final ServerMaps maps = new ServerMaps();
    private final GenerationService tasks;
    private final ServerTerrain terrain;
    private final TerrainUpdates updates;
    private final ChunkerCommand command;
    private final Set<WorldServer> revisit = new HashSet<>();
    private Settings settings;
    private boolean manualTurn = true;

    public ChunkerServer(MinecraftServer server, File config, Path root, TerrainNetwork network, PreviewSources sources)
        throws IOException {
        this.server = server;
        this.config = config;
        settings = Settings.load(config);
        tasks = new GenerationService(
            root,
            config.toPath()
                .resolveSibling("chunker/data"),
            dim -> ChunkAccess.regionDirectory(ChunkAccess.loadWorld(dim)));
        ServerTerrain created = null;
        try {
            created = new ServerTerrain(access, network, sources, settings);
            terrain = created;
            updates = new TerrainUpdates(access, terrain);
            command = new ChunkerCommand(this);
            tasks.addListener(progress -> {
                switch (progress.state()) {
                    case PAUSED, COMPLETE, CANCELLED -> terrain.releaseManual(
                        progress.selection()
                            .dimension());
                    default -> {}
                }
            });
            tasks.addListener(command::report);
            tasks.restore(settings.resumeOnStart());
        } catch (IOException | RuntimeException error) {
            if (created != null) created.close();
            tasks.close();
            throw error;
        }
        MinecraftForge.EVENT_BUS.register(access);
        MinecraftForge.EVENT_BUS.register(updates);
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance()
            .bus()
            .register(this);
    }

    public GenerationService tasks() {
        return tasks;
    }

    public ChunkerCommand command() {
        return command;
    }

    public MinecraftServer server() {
        return server;
    }

    public Settings settings() {
        return settings;
    }

    public double mspt() {
        return budget.mspt();
    }

    public ServerTerrain.Statistics statistics() {
        return terrain.statistics();
    }

    public double tps() {
        return budget.tps();
    }

    public double budgetMillis() {
        return budget.budgetMillis();
    }

    public int mapPlayers() {
        return maps.players();
    }

    public long mapSent() {
        return maps.sent();
    }

    public void configureMap(String key, String value) {
        Settings.set(config, "maps", key, value);
        reload();
    }

    public void configure(String key, String value) {
        String category = switch (key) {
            case "updateSeconds" -> "tasks";
            case "mode", "radius" -> "terrain";
            default -> "performance";
        };
        Settings.set(config, category, key, value);
        reload();
    }

    public void reload() {
        settings = Settings.load(config);
        terrain.configure(settings);
        maps.configure(
            server.getConfigurationManager().playerEntityList,
            settings.map(),
            command::canCommandSenderUseCommand);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void saved(ChunkDataEvent.Save event) {
        if (!(event.world instanceof WorldServer world) || !access.isOwnerThread()) return;
        maps.saved(world, event.getChunk());
    }

    public void queued(Chunk chunk) {
        if (chunk.worldObj instanceof WorldServer world && access.isOwnerThread()) maps.queued(world, chunk);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void placed(BlockEvent.PlaceEvent event) {
        changed(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void broken(BlockEvent.BreakEvent event) {
        changed(event);
    }

    private void changed(BlockEvent event) {
        if (event.world instanceof WorldServer world && access.observingWorldChanges() && maps.players() > 0)
            maps.changed(world, new ChunkPos(event.x >> 4, event.z >> 4));
    }

    @SubscribeEvent
    public void unload(WorldEvent.Unload event) {
        if (event.world instanceof WorldServer world) {
            revisit.remove(world);
            maps.unload(world);
            terrain.unload(world);
        }
    }

    @SubscribeEvent
    public void tick(ServerTickEvent event) {
        if (event.phase == Phase.START) {
            budget.begin();
            return;
        }
        try {
            PanelNetwork.tick(this);
            access.reads()
                .tick();
            terrain.tick(server.getConfigurationManager().playerEntityList);
            tasks.maintain(settings.updateSeconds());
            budget.open(settings.performance());
            maps.tick(
                server.getConfigurationManager().playerEntityList,
                settings.map(),
                command::canCommandSenderUseCommand,
                budget::available);
            if (!budget.available()) return;
            revisit.clear();
            try (var batch = access.beginBatch()) {
                while (budget.available()) {
                    boolean progressed = manualTurn ? manualStep() || terrain.step() : terrain.step() || manualStep();
                    if (!progressed) break;
                    manualTurn = !manualTurn;
                    budget.used();
                }
            }
            // Prefetch reads for the next tick once this tick's ordered generation steps have completed.
            if (budget.canPrefetch()) {
                terrain.prefetch();
                for (var world : revisit) {
                    if (!budget.canPrefetch()) break;
                    if (!ChunkAccess.canGenerate(world)) continue;
                    tasks.lookAhead(
                        world.provider.dimensionId,
                        settings.chunksPerTick(),
                        pos -> terrain.prefetchManual(world, pos));
                }
            }
        } finally {
            budget.end();
        }
    }

    private boolean manualStep() {
        return tasks.step(
            ChunkAccess::canGenerate,
            (dimension, pos) -> terrain
                .manualAhead(dimension, pos, revisit::add, distance -> tasks.following(dimension, distance)));
    }

    @Override
    public void close() {
        FMLCommonHandler.instance()
            .bus()
            .unregister(this);
        MinecraftForge.EVENT_BUS.unregister(this);
        MinecraftForge.EVENT_BUS.unregister(access);
        MinecraftForge.EVENT_BUS.unregister(updates);
        PanelNetwork.clear();
        try (terrain; maps) {
            tasks.close();
        }
    }
}
