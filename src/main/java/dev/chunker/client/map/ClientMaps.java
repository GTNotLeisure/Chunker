package dev.chunker.client.map;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.zip.Inflater;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.network.NetworkManager;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraftforge.client.ClientCommandHandler;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.ClientCustomPacketEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.ClientDisconnectionFromServerEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.CustomPacketRegistrationEvent;
import cpw.mods.fml.relauncher.Side;
import dev.chunker.Chunker;
import dev.chunker.config.MapPolicy;
import dev.chunker.config.Settings;
import dev.chunker.integration.Mods;
import dev.chunker.network.MapNetwork;
import dev.chunker.network.MapPacket;
import dev.chunker.network.MapPacket.Kind;
import dev.chunker.terrain.MapSurface;

public class ClientMaps extends CommandBase {

    private final Minecraft game = Minecraft.getMinecraft();
    private final File config;
    private final boolean installed = Mods.JOURNEYMAP.isModLoaded();
    private volatile NetworkManager advertised;
    private volatile Receiver receiver;
    private NetworkManager connection;
    private MapPolicy policy;
    private int serial;
    private int retry;
    private String status = "waiting";

    public ClientMaps(File config, MapPolicy policy) {
        this.config = config;
        this.policy = policy;
        ClientCommandHandler.instance.registerCommand(this);
        if (!installed) return;
        MapNetwork.registerClient(this);
        FMLCommonHandler.instance()
            .bus()
            .register(this);
    }

    @SubscribeEvent
    public void registration(CustomPacketRegistrationEvent<?> event) {
        if (event.side != Side.CLIENT) return;
        var names = event.registrations;
        boolean registering = "REGISTER".equals(event.operation);
        if (registering && names.contains(MapNetwork.CHANNEL)) advertised = event.manager;
        else if (advertised == event.manager
            && (names.contains(MapNetwork.CHANNEL) || registering && names.contains("FML|HS") && names.contains("FML")))
            advertised = null;
    }

    @SubscribeEvent
    public void disconnect(ClientDisconnectionFromServerEvent event) {
        if (advertised == event.manager) advertised = null;
        var current = receiver;
        if (current != null && current.manager == event.manager) current.closed = true;
    }

    @SubscribeEvent
    public void packet(ClientCustomPacketEvent event) {
        var current = receiver;
        if (current == null || current.closed || current.manager != event.manager) return;
        var packet = MapPacket.read(event.packet.payload(), true);
        if (packet == null || packet.session() != current.id || packet.dimension() != current.dimension) return;
        if (packet.kind() == Kind.DENIED) current.denied = true;
        else if (!current.inbox.offer(packet)) current.closed = true;
    }

    public void configure(MapPolicy value) {
        if (policy.receive() != value.receive() || policy.overwrite() != value.overwrite()
            || policy.refresh() != value.refresh()) {
            stop();
            retry = 0;
        }
        policy = value;
    }

    public void tick(NetworkManager manager) {
        if (!installed) return;
        if (connection != manager) {
            stop();
            connection = manager;
            retry = 0;
        }
        var current = receiver;
        if (current != null && (current.closed || current.world != game.theWorld || current.denied)) {
            stop();
            if (current.denied) {
                status = "denied";
                retry = 40;
            }
        }
        if (!policy.receive() || manager == null
            || !manager.isChannelOpen()
            || game.thePlayer == null
            || game.theWorld == null
            || !manager.isLocalChannel() && manager != advertised) {
            stop();
            return;
        }
        if (game.isGamePaused()) return;
        if (retry > 0) {
            retry--;
            return;
        }
        try {
            if (receiver == null) {
                var images = JourneyMapImages.connect(game);
                if (images == null) {
                    retry = 20;
                    status = "waiting";
                    return;
                }
                receiver = new Receiver(manager, game.theWorld, images, ++serial, policy);
                MapNetwork.request(receiver.control(policy.refresh() ? Kind.FOLLOW : Kind.SUBSCRIBE));
                status = "active";
            }
            receiver.tick(policy.renderPerTick());
        } catch (InterruptedException interrupted) {
            Thread.currentThread()
                .interrupt();
            stop();
        } catch (ReflectiveOperationException | ExecutionException | RuntimeException | LinkageError error) {
            Chunker.LOG.warn("JourneyMap synchronization paused", error);
            stop();
            retry = 200;
            status = "error";
        }
    }

    private void stop() {
        var current = receiver;
        if (current == null) return;
        current.closed = true;
        receiver = null;
        status = "waiting";
        var handler = game.getNetHandler();
        if (handler != null && current.manager == handler.getNetworkManager()
            && current.manager.isChannelOpen()
            && !current.denied) MapNetwork.request(current.control(Kind.STOP));
    }

    private class Receiver {

        private final NetworkManager manager;
        private final WorldClient world;
        private final JourneyMapImages images;
        private final int id;
        private final int dimension;
        private final boolean overwrite;
        private final boolean follow;
        private final ArrayBlockingQueue<MapPacket> inbox = new ArrayBlockingQueue<>(MapPacket.WINDOW + 4);
        private volatile boolean closed;
        private volatile boolean denied;
        private Future<MapPacket> pending;
        private int heartbeat;
        private volatile int processed;
        private volatile int painted;
        private volatile int skipped;
        private volatile boolean idle;

        private Receiver(NetworkManager manager, WorldClient world, JourneyMapImages images, int id,
            MapPolicy preferences) {
            this.manager = manager;
            this.world = world;
            this.images = images;
            this.id = id;
            this.dimension = world.provider.dimensionId;
            overwrite = preferences.overwrite();
            follow = preferences.refresh();
        }

        private MapPacket control(Kind kind) {
            return new MapPacket(kind, id, dimension, processed);
        }

        private void tick(int limit) throws InterruptedException, ExecutionException {
            if (!images.active(game)) {
                stop();
                return;
            }
            if (pending != null && pending.isDone()) {
                var reply = pending.get();
                pending = null;
                if (reply != null && !closed && !denied) {
                    MapNetwork.request(reply);
                    heartbeat = 0;
                }
            }
            if (++heartbeat >= 40) {
                MapNetwork.request(control(Kind.ACK));
                heartbeat = 0;
            }
            if (pending == null && !inbox.isEmpty()) pending = images.executor()
                .submit(() -> render(limit));
        }

        private MapPacket render(int limit) throws IOException {
            if (closed || denied || !images.active(game)) return null;
            var decoder = new Inflater();
            try {
                for (int i = 0; i < limit && !closed && !denied; i++) {
                    var packet = inbox.poll();
                    if (packet == null) break;
                    if (packet.kind() == Kind.IDLE) {
                        idle = true;
                        continue;
                    }
                    boolean refresh = packet.kind() == Kind.UPDATE;
                    if (refresh && !follow) throw new IOException("Unrequested live surface");
                    if (!refresh) idle = false;
                    if (packet.kind() == Kind.OFFER) {
                        var slots = packet.slots();
                        var wanted = overwrite ? slots : images.missing(packet.pos(), slots);
                        skipped += slots.cardinality() - wanted.cardinality();
                        return new MapPacket(Kind.WANT, id, dimension, processed, packet.pos(), wanted.toByteArray());
                    }
                    if (packet.sequence() != processed + 1) throw new IOException("Out of order JourneyMap surface");
                    var surface = MapSurface.decode(packet.data(), decoder);
                    if (images.paint(packet.pos(), surface, overwrite, refresh)) painted++;
                    else skipped++;
                    processed++;
                }
                return control(Kind.ACK);
            } finally {
                decoder.end();
                images.finish();
            }
        }
    }

    @Override
    public String getCommandName() {
        return "chunkermap";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/chunkermap <status|on|off|rescan|renderPerTick|overwrite|refresh>";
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
        String action = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        if (args.length == 1 && ("on".equals(action) || "off".equals(action))) {
            set("receiveMap", "on".equals(action));
        } else if (args.length == 1 && "rescan".equals(action)) {
            stop();
            retry = 0;
        } else if (args.length == 2 && "renderpertick".equals(action)) {
            set("renderPerTick", parseIntBounded(sender, args[1], 1, 128));
        } else if (args.length == 2 && "refresh".equals(action) && toggle(args[1])) {
            set("refreshMap", "on".equalsIgnoreCase(args[1]));
        } else if (args.length == 2 && "overwrite".equals(action) && toggle(args[1])) {
            set("overwriteMap", "on".equalsIgnoreCase(args[1]));
        } else if (args.length > 1 || !"status".equals(action)) {
            sender.addChatMessage(new ChatComponentTranslation("chunker.map.client.usage"));
            return;
        }
        var current = receiver;
        sender.addChatMessage(
            new ChatComponentTranslation(
                "chunker.map.client.status",
                new ChatComponentTranslation("chunker.map.client." + state(current)),
                current == null ? 0 : current.painted,
                current == null ? 0 : current.skipped,
                current == null ? 0 : current.inbox.size(),
                policy.renderPerTick(),
                policy.overwrite(),
                policy.refresh()));
    }

    private static boolean toggle(String value) {
        return "on".equalsIgnoreCase(value) || "off".equalsIgnoreCase(value);
    }

    private String state(Receiver current) {
        if (!policy.receive()) return "off";
        if (!installed) return "missing";
        if (connection != null && !connection.isLocalChannel() && connection != advertised) return "server";
        return current != null && current.idle ? "idle" : status;
    }

    private void set(String key, Object value) {
        Settings.set(config, "client", key, value.toString());
        configure(
            Settings.load(config)
                .map());
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args.length == 1) return getListOfStringsMatchingLastWord(
            args,
            "status",
            "on",
            "off",
            "rescan",
            "renderPerTick",
            "overwrite",
            "refresh");
        if (args.length == 2 && ("overwrite".equalsIgnoreCase(args[0]) || "refresh".equalsIgnoreCase(args[0])))
            return getListOfStringsMatchingLastWord(args, "on", "off");
        return List.of();
    }
}
