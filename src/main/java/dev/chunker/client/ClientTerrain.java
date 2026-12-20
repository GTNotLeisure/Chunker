package dev.chunker.client;

import java.io.File;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.network.NetworkManager;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraftforge.client.ClientCommandHandler;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent.ClientTickEvent;
import cpw.mods.fml.common.gameevent.TickEvent.Phase;
import cpw.mods.fml.common.network.FMLNetworkEvent.ClientCustomPacketEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.ClientDisconnectionFromServerEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.CustomPacketRegistrationEvent;
import cpw.mods.fml.relauncher.Side;
import dev.chunker.client.dh.DistantStorage;
import dev.chunker.client.dh.DistantTerrain;
import dev.chunker.client.map.ClientMaps;
import dev.chunker.client.panel.PanelController;
import dev.chunker.config.Settings;
import dev.chunker.integration.Mods;
import dev.chunker.network.Protocol;
import dev.chunker.network.TerrainNetwork;
import dev.chunker.network.WorldIdentityNetwork;

public class ClientTerrain extends CommandBase {

    private static final Logger LOG = LogManager.getLogger("Chunker");
    private final Minecraft game = Minecraft.getMinecraft();
    private final TerrainNetwork network;
    private final File config;
    private final ClientMaps maps;
    private Settings settings;
    private NetworkManager connection;
    private volatile NetworkManager advertised;
    private volatile ClientSession session;
    private TerrainSink sink;
    private boolean distant = Mods.DISTANT_HORIZONS.isModLoaded();
    private Boolean enabled;
    private int serial;
    private int retry;

    public ClientTerrain(TerrainNetwork network, File config) {
        this.network = network;
        this.config = config;
        this.settings = Settings.load(config);
        maps = new ClientMaps(config, settings.map());
        network.registerClient(this);
        if (distant || Mods.ROXY.isModLoaded()) ClientWorldIdentity.initialize();
        FMLCommonHandler.instance()
            .bus()
            .register(this);
        ClientCommandHandler.instance.registerCommand(this);
        PanelController.initialize(this);
    }

    @SubscribeEvent
    public void registration(CustomPacketRegistrationEvent<?> event) {
        if (event.side != Side.CLIENT) return;
        var names = event.registrations;
        boolean register = "REGISTER".equals(event.operation);
        // A full FML handshake resets the channel list from any previous backend server.
        boolean reset = register && names.contains("FML|HS") && names.contains("FML");
        if (register && names.contains(Protocol.CHANNEL)) advertised = event.manager;
        else if ((reset || names.contains(Protocol.CHANNEL)) && advertised == event.manager) advertised = null;
        if (reset || names.contains(WorldIdentityNetwork.CHANNEL))
            ClientWorldIdentity.advertise(event.manager, register && names.contains(WorldIdentityNetwork.CHANNEL));
    }

    @SubscribeEvent
    public void disconnect(ClientDisconnectionFromServerEvent event) {
        if (advertised == event.manager) advertised = null;
        ClientWorldIdentity.advertise(event.manager, false);
    }

    @SubscribeEvent
    public void packet(ClientCustomPacketEvent event) {
        var current = session;
        if (current == null || !current.accepts(event.manager)) return;
        var data = event.packet.payload();
        if (data.readableBytes() <= Protocol.HEADER_BYTES
            || data.readableBytes() > Protocol.HEADER_BYTES + Protocol.PART_BYTES) return;
        var bytes = new byte[data.readableBytes()];
        data.readBytes(bytes);
        current.receive(bytes);
    }

    @SubscribeEvent
    public void tick(ClientTickEvent event) {
        if (event.phase != Phase.END) return;
        var handler = game.getNetHandler();
        var manager = handler == null ? null : handler.getNetworkManager();
        ClientWorldIdentity.retain(manager, game.theWorld);
        if (connection != manager) {
            connection = manager;
            enabled = null;
            retry = 0;
            if (manager != null) {
                settings = Settings.load(config);
                maps.configure(settings.map());
            }
        }
        maps.tick(manager);
        var renderer = renderer();
        if (sink != renderer) {
            if (session != null) stop(manager);
            if (sink != null) {
                try {
                    sink.close();
                } catch (RuntimeException | LinkageError error) {
                    LOG.warn("Could not release the terrain receiver", error);
                }
            }
            sink = renderer;
        }
        boolean active = manager != null && manager.isChannelOpen()
            && game.thePlayer != null
            && sink != null
            && (manager.isLocalChannel() || manager == advertised)
            && enabled(manager);
        if (session != null && (!active || !session.matches(manager, game.theWorld))) stop(manager);
        if (!active || game.isGamePaused()) return;
        if (retry > 0) {
            retry--;
            return;
        }
        try {
            if (session == null) {
                session = new ClientSession(manager, game.theWorld, ++serial, settings.queueSize());
                LOG.info(
                    "{} terrain receiver active in dimension {} (local={})",
                    rendererName(),
                    game.theWorld.provider.dimensionId,
                    manager.isLocalChannel());
            }
            RoxyCapture.subscribe(sink == RoxyCapture.forWorld(game.theWorld));
            if (session.error() != null) throw new IllegalStateException("Cannot decode terrain", session.error());
            var request = session.tick(sink);
            if (request != null) network.request(request);
        } catch (RuntimeException | LinkageError error) {
            LOG.warn("Distant terrain paused for five seconds", error);
            retry = 100;
            stop(manager);
        }
    }

    private TerrainSink renderer() {
        var world = game.theWorld;
        var roxy = RoxyCapture.forWorld(world);
        if (!distant) return roxy;
        try {
            DistantStorage.update(world != null && ClientWorldIdentity.supported(connection));
            if (roxy != null || world == null) return roxy;
            if (sink instanceof DistantTerrain current && current.valid(world)) return current;
            return DistantTerrain.connect(world);
        } catch (RuntimeException | LinkageError error) {
            distant = false;
            LOG.warn("Distant Horizons integration unavailable for this client", error);
            return roxy;
        }
    }

    public String rendererName() {
        if (sink == null) return "";
        return sink == RoxyCapture.forWorld(game.theWorld) ? "Roxy" : "Distant Horizons";
    }

    private boolean enabled(NetworkManager manager) {
        return enabled == null ? manager.isLocalChannel() || settings.receiveRemote() : enabled;
    }

    private void stop(NetworkManager manager) {
        var old = session;
        session = null;
        if (old == null) return;
        boolean notify = manager != null && old.accepts(manager) && manager.isChannelOpen();
        old.close();
        RoxyCapture.subscribe(false);
        LOG.info("Terrain receiver closed, {} delivered, {} skipped", old.delivered(), old.skipped());
        if (notify) network.request(old.unsubscribe());
    }

    @Override
    public String getCommandName() {
        return "chunkerlod";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/chunkerlod <on|off|status|panel>";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        return true;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length == 1 && "panel".equalsIgnoreCase(args[0])) {
            PanelController.open();
            return;
        }
        if (args.length == 1 && "on".equalsIgnoreCase(args[0])) receive(true);
        else if (args.length == 1 && "off".equalsIgnoreCase(args[0])) receive(false);
        else if (args.length > 1 || args.length == 1 && !"status".equalsIgnoreCase(args[0])) {
            sender.addChatMessage(new ChatComponentTranslation("chunker.lod.usage"));
            return;
        }
        var handler = game.getNetHandler();
        if (handler == null) return;
        var manager = handler.getNetworkManager();
        String key = !enabled(manager) ? "off"
            : sink == null ? "renderer" : !manager.isLocalChannel() && advertised != manager ? "server" : "on";
        sender.addChatMessage(
            new ChatComponentTranslation(
                "chunker.lod." + key,
                session == null ? 0 : session.delivered(),
                pending(),
                Math.round(rate()),
                rendererName()));
    }

    public void receive(boolean value) {
        enabled = value;
    }

    public boolean receiving() {
        return connection != null && enabled(connection);
    }

    public boolean available() {
        return connection != null && (connection.isLocalChannel() || connection == advertised);
    }

    public boolean attached() {
        return sink != null;
    }

    public int delivered() {
        var current = session;
        return current == null ? 0 : current.delivered();
    }

    public double rate() {
        var current = session;
        return current == null ? 0 : current.rate();
    }

    public int pending() {
        return sink == null ? 0 : sink.pending();
    }

    public void reload() {
        var next = Settings.load(config);
        maps.configure(next.map());
        if (settings.receiveRemote() != next.receiveRemote()) enabled = null;
        if (settings.queueSize() != next.queueSize() && session != null) stop(connection);
        settings = next;
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        return args.length == 1 ? getListOfStringsMatchingLastWord(args, "on", "off", "status", "panel") : List.of();
    }
}
