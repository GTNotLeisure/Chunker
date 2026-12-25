package dev.chunker.client.map;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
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
import dev.chunker.area.ChunkPos;
import dev.chunker.config.MapPolicy;
import dev.chunker.config.Settings;
import dev.chunker.integration.Mods;
import dev.chunker.network.MapNetwork;
import dev.chunker.network.MapPacket;
import dev.chunker.network.MapPacket.Kind;
import dev.chunker.terrain.MapSurface;

public class ClientMaps extends CommandBase {

    private static final int TIMEOUT_TICKS = 600;
    private final Minecraft game = Minecraft.getMinecraft();
    private final File config;
    private final EnumSet<Destination> installed = EnumSet.noneOf(Destination.class);
    private final EnumSet<Destination> failed = EnumSet.noneOf(Destination.class);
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
        for (var destination : Destination.values()) {
            if (destination.mod.isModLoaded()) installed.add(destination);
        }
        if (installed.isEmpty()) return;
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
        if (installed.isEmpty()) return;
        if (connection != manager) {
            stop();
            failed.clear();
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
                var next = new Receiver(manager, game.theWorld, ++serial, policy);
                if (!next.discover()) {
                    next.decoder.end();
                    retry = 20;
                    status = failed.isEmpty() ? "waiting" : "error";
                    return;
                }
                receiver = next;
                MapNetwork.request(receiver.control(policy.refresh() ? Kind.FOLLOW : Kind.SUBSCRIBE));
                status = "active";
            }
            receiver.tick(policy.renderPerTick());
        } catch (IOException | RuntimeException | LinkageError error) {
            Chunker.LOG.warn("Map synchronization paused", error);
            stop();
            retry = 200;
            status = "error";
        }
    }

    private void stop() {
        var current = receiver;
        if (current == null) return;
        current.closed = true;
        current.decoder.end();
        receiver = null;
        current.images.values()
            .forEach(MapImages::close);
        status = "waiting";
        var handler = game.getNetHandler();
        if (handler != null && current.manager == handler.getNetworkManager()
            && current.manager.isChannelOpen()
            && !current.denied) MapNetwork.request(current.control(Kind.STOP));
    }

    private enum Destination {

        JOURNEY(Mods.JOURNEYMAP),
        WAYFARER(Mods.WAYFARER),
        WORLD_MAP(Mods.XAERO_WORLD_MAP),
        MINIMAP(Mods.XAERO_MINIMAP);

        private final Mods mod;

        Destination(Mods mod) {
            this.mod = mod;
        }

        private MapImages connect(Minecraft game) throws ReflectiveOperationException {
            return switch (this) {
                case JOURNEY -> JourneyMapImages.connect(game);
                case WAYFARER -> WayfarerImages.connect(game);
                case WORLD_MAP -> XaeroImages.connect(game);
                case MINIMAP -> MinimapImages.connect(game);
            };
        }
    }

    private record Tile(ChunkPos pos, MapSurface surface, boolean refresh) {}

    private record Draw(BitSet painted, BitSet wanted) {}

    private class Receiver {

        private final NetworkManager manager;
        private final WorldClient world;
        private final EnumMap<Destination, MapImages> images = new EnumMap<>(Destination.class);
        private final EnumMap<Destination, CompletableFuture<Draw>> work = new EnumMap<>(Destination.class);
        private final Inflater decoder = new Inflater();
        private final List<Tile> tiles = new ArrayList<>();
        private int waiting;
        private int discovery;
        private MapPacket offer;
        private final int id;
        private final int dimension;
        private final boolean overwrite;
        private final boolean follow;
        private final ArrayBlockingQueue<MapPacket> inbox = new ArrayBlockingQueue<>(MapPacket.WINDOW + 4);
        private volatile boolean closed;
        private volatile boolean denied;
        private int heartbeat;
        private volatile int processed;
        private volatile int painted;
        private volatile int skipped;
        private volatile boolean idle;

        private Receiver(NetworkManager manager, WorldClient world, int id, MapPolicy preferences) {
            this.manager = manager;
            this.world = world;
            this.id = id;
            this.dimension = world.provider.dimensionId;
            overwrite = preferences.overwrite();
            follow = preferences.refresh();
        }

        private MapPacket control(Kind kind) {
            return new MapPacket(kind, id, dimension, processed);
        }

        private boolean discover() {
            int before = images.size();
            for (var destination : installed) {
                if (images.containsKey(destination) || failed.contains(destination)) continue;
                try {
                    var target = destination.connect(game);
                    if (target != null) images.put(destination, target);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                    fail(destination, error);
                }
            }
            return images.size() > before;
        }

        private void fail(Destination destination, Throwable error) {
            failed.add(destination);
            Chunker.LOG.warn("Map integration paused until rescan or reconnect: " + destination, error);
        }

        private void tick(int limit) throws IOException {
            for (var entry : images.entrySet()) {
                try {
                    if (entry.getValue()
                        .active(game)) continue;
                } catch (RuntimeException | LinkageError error) {
                    fail(entry.getKey(), error);
                }
                stop();
                return;
            }
            // Restart the scan when another map finishes loading so it also receives earlier regions.
            if (++discovery >= 60) {
                discovery = 0;
                if (discover()) {
                    stop();
                    return;
                }
            }
            if (++heartbeat >= 40) {
                MapNetwork.request(control(Kind.ACK));
                heartbeat = 0;
            }
            if (!work.isEmpty() && !complete()) return;
            if (inbox.isEmpty() || closed || denied) return;

            long prepared = Long.MIN_VALUE;
            while (tiles.size() < limit && !closed && !denied) {
                var packet = inbox.peek();
                if (packet == null) break;
                if (packet.kind() == Kind.IDLE) {
                    if (!tiles.isEmpty()) break;
                    inbox.remove();
                    idle = true;
                    continue;
                }
                if (packet.kind() == Kind.OFFER) {
                    offer = inbox.remove();
                    // Overlap native region reads with the server's offer round trip.
                    if (offer.data().length != 0) prepare(
                        new ChunkPos(
                            offer.pos()
                                .x() << 5,
                            offer.pos()
                                .z() << 5),
                        true);
                    idle = false;
                    break;
                }
                boolean refresh = packet.kind() == Kind.UPDATE;
                if (refresh && !follow) throw new IOException("Unrequested live surface");
                if (packet.sequence() != processed + tiles.size() + 1)
                    throw new IOException("Out of order map surface");
                // Region readiness is shared by adjacent tiles within a single client tick.
                var pos = packet.pos();
                long region = ChunkPos.key(pos.x() >> 5, pos.z() >> 5);
                if (region != prepared && !prepare(pos, false)) break;
                prepared = region;
                inbox.remove();
                if (!refresh) idle = false;
                tiles.add(new Tile(packet.pos(), MapSurface.decode(packet.data(), decoder), refresh));
            }
            if (tiles.isEmpty() && offer == null || closed || denied) return;
            for (var entry : images.entrySet()) {
                var target = entry.getValue();
                var executor = tiles.isEmpty() && overwrite ? null : target.executor();
                try {
                    var result = executor == null ? CompletableFuture.completedFuture(draw(target))
                        : CompletableFuture.supplyAsync(() -> draw(target), executor);
                    work.put(entry.getKey(), result);
                } catch (RuntimeException | LinkageError error) {
                    fail(entry.getKey(), error);
                    stop();
                    return;
                }
            }
            complete();
        }

        private boolean prepare(ChunkPos pos, boolean prefetch) {
            Destination pending = null;
            for (var entry : images.entrySet()) {
                try {
                    if (!entry.getValue()
                        .ready(pos)) pending = entry.getKey();
                } catch (RuntimeException | LinkageError error) {
                    fail(entry.getKey(), error);
                    stop();
                    return false;
                }
            }
            if (pending == null) {
                waiting = 0;
                return true;
            }
            if (!prefetch && ++waiting >= TIMEOUT_TICKS) {
                fail(pending, new IllegalStateException("Timed out preparing map region for " + pos));
                stop();
            }
            return false;
        }

        private Draw draw(MapImages target) {
            var paintedTiles = new BitSet(tiles.size());
            var wanted = new BitSet();
            if (closed || denied || !target.active(game)) return new Draw(paintedTiles, wanted);
            try {
                for (int i = 0; i < tiles.size() && !closed && !denied; i++) {
                    var tile = tiles.get(i);
                    if (target.paint(tile.pos(), tile.surface(), overwrite, tile.refresh())) paintedTiles.set(i);
                }
                if (offer != null && !closed && !denied) {
                    var slots = offer.slots();
                    wanted = target.wanted(offer.pos(), slots, overwrite);
                }
                return new Draw(paintedTiles, wanted);
            } finally {
                if (!tiles.isEmpty()) target.finish();
            }
        }

        // ACK only once every destination has finished. Count a shared tile once even if multiple maps drew it.
        private boolean complete() {
            for (var entry : work.entrySet()) {
                if (entry.getValue()
                    .isDone()) continue;
                if (++waiting >= TIMEOUT_TICKS) {
                    fail(entry.getKey(), new IllegalStateException("Map renderer timed out"));
                    stop();
                }
                return false;
            }
            waiting = 0;
            var drawn = new BitSet();
            var wanted = new BitSet();
            for (var entry : work.entrySet()) {
                try {
                    var result = entry.getValue()
                        .join();
                    drawn.or(result.painted());
                    wanted.or(result.wanted());
                } catch (RuntimeException error) {
                    fail(entry.getKey(), error);
                    stop();
                    return false;
                }
            }
            work.clear();
            processed += tiles.size();
            int count = drawn.cardinality();
            painted += count;
            skipped += tiles.size() - count;
            tiles.clear();
            if (closed || denied) return false;
            if (offer == null) MapNetwork.request(control(Kind.ACK));
            else {
                skipped += offer.slots()
                    .cardinality() - wanted.cardinality();
                MapNetwork
                    .request(new MapPacket(Kind.WANT, id, dimension, processed, offer.pos(), wanted.toByteArray()));
                offer = null;
            }
            heartbeat = 0;
            return true;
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
            failed.clear();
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
        if (installed.isEmpty()) return "missing";
        if (connection != null && !connection.isLocalChannel() && connection != advertised) return "server";
        return current != null && current.idle ? "idle" : status;
    }

    private void set(String key, Object value) {
        Settings.set(config, "maps", key, value.toString());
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
