package dev.chunker;

import java.io.File;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.storage.SaveFormatOld;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerAboutToStartEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppedEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import dev.chunker.client.ClientTerrain;
import dev.chunker.config.ChunkerConfig;
import dev.chunker.core.Mixins;
import dev.chunker.integration.BuriedLight;
import dev.chunker.integration.GeodePlanning;
import dev.chunker.integration.LightSources;
import dev.chunker.integration.OreLayers;
import dev.chunker.integration.OrePlanning;
import dev.chunker.network.MapNetwork;
import dev.chunker.network.PanelNetwork;
import dev.chunker.network.TerrainNetwork;
import dev.chunker.network.WorldIdentityNetwork;
import dev.chunker.server.ChunkerServer;
import dev.chunker.storage.WorldLock;
import dev.chunker.task.GenerationService;
import dev.chunker.terrain.MapPlanning;
import dev.chunker.terrain.PreviewSources;

@Mod(
    modid = Chunker.ID,
    name = "Chunker",
    version = Tags.VERSION,
    acceptedMinecraftVersions = "[1.7.10]",
    guiFactory = "dev.chunker.client.ChunkerGuiFactory",
    acceptableRemoteVersions = "*",
    dependencies = "required-after:gtnhlib@[0.11.58,);after:roxy;after:distanthorizons;after:rwg2;after:journeymap"
        + ";after:wayfarmap;after:XaeroWorldMap;after:XaeroMinimap")
public class Chunker {

    public static final String ID = "chunker";
    public static final Logger LOG = LogManager.getLogger("Chunker");
    public static final PreviewSources PREVIEWS = new PreviewSources();
    @Mod.Instance(ID)
    public static Chunker instance;
    private File config;
    private TerrainNetwork network;
    private WorldLock lock;
    private ChunkerServer server;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        config = ChunkerConfig.register();
        network = new TerrainNetwork();
        MapNetwork.initialize();
        WorldIdentityNetwork.initialize();
        PanelNetwork.initialize();
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        if (Mixins.supportsRwgTerrain()) MapPlanning.references();
        if (BuriedLight.supported()) LightSources.plans();
        if (Mixins.supportsGeodes()) GeodePlanning.planes();
        if (Mixins.supportsOreLayers()) OreLayers.series();
        MinecraftForge.ORE_GEN_BUS.register(new OrePlanning());
    }

    @Mod.EventHandler
    @SideOnly(Side.CLIENT)
    public void clientInit(FMLInitializationEvent event) {
        new ClientTerrain(network, config);
    }

    @Mod.EventHandler
    public void beforeLoad(FMLServerAboutToStartEvent event) throws IOException {
        var host = event.getServer();
        // Avoid opening a SaveHandler here because its constructor immediately writes session.lock.
        if (host.getActiveAnvilConverter() instanceof SaveFormatOld saves && host.getFolderName() != null)
            lock = new WorldLock(new File(saves.savesDirectory, host.getFolderName()).toPath());
    }

    @Mod.EventHandler
    public void starting(FMLServerStartingEvent event) throws IOException {
        var root = Objects.requireNonNull(DimensionManager.getCurrentSaveRootDirectory())
            .toPath();
        // Custom save providers may only expose the real save directory after the world is created.
        if (lock == null || !lock.guards(root)) {
            try (var previous = lock) {
                lock = new WorldLock(root);
            }
        }
        try {
            server = new ChunkerServer(event.getServer(), config, root, network, PREVIEWS);
            WorldIdentityNetwork.open(
                root,
                event.getServer()
                    .isSinglePlayer());
            event.registerServerCommand(server.command());
            LOG.info(
                "Ready for {} in {} with automatic terrain mode {}",
                event.getServer()
                    .getFolderName(),
                root,
                server.settings()
                    .mode());
        } catch (IOException | RuntimeException error) {
            LOG.error("Chunker could not open this save. Generation is disabled.", error);
        }
    }

    @Mod.EventHandler
    public void stopped(FMLServerStoppedEvent event) {
        WorldIdentityNetwork.close();
        try (var activeLock = lock; var activeServer = server) {
            // Shut down tasks and workers before releasing the world lock, even if startup failed partway through.
        } catch (IOException error) {
            LOG.warn("Failed to close Chunker resources", error);
        } finally {
            server = null;
            lock = null;
        }
    }

    public File configFile() {
        return config;
    }

    public void queued(Chunk chunk) {
        if (server != null) server.queued(chunk);
    }

    public Optional<GenerationService> tasks() {
        return Optional.ofNullable(server)
            .map(ChunkerServer::tasks);
    }
}
