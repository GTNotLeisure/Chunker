package dev.chunker.network;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.command.CommandException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetworkManager;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLEventChannel;
import cpw.mods.fml.common.network.FMLNetworkEvent.ClientCustomPacketEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.ServerCustomPacketEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.ServerDisconnectionFromClientEvent;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import dev.chunker.Chunker;
import dev.chunker.network.PanelProtocol.Action;
import dev.chunker.network.PanelProtocol.Job;
import dev.chunker.network.PanelProtocol.Request;
import dev.chunker.network.PanelProtocol.Result;
import dev.chunker.network.PanelProtocol.View;
import dev.chunker.server.ChunkerServer;
import io.netty.buffer.Unpooled;

public class PanelNetwork {

    private static final FMLEventChannel CHANNEL = NetworkRegistry.INSTANCE
        .newEventDrivenChannel(PanelProtocol.CHANNEL);
    private static final Map<NetworkManager, Inbox> REQUESTS = new ConcurrentHashMap<>();
    private static final AtomicReference<byte[]> RESPONSE = new AtomicReference<>();
    private static final AtomicBoolean RELOAD = new AtomicBoolean();

    private static class Inbox {

        // Capacity of 2 allows an action packet to be queued while a status poll is already in flight.
        private final ArrayBlockingQueue<byte[]> packets = new ArrayBlockingQueue<>(2);
        private int nextTick;
    }

    private PanelNetwork() {}

    public static void initialize() {
        var network = new PanelNetwork();
        CHANNEL.register(network);
        FMLCommonHandler.instance()
            .bus()
            .register(network);
    }

    public static void clear() {
        REQUESTS.clear();
        RELOAD.set(false);
    }

    public static void reloadLocal() {
        RELOAD.set(true);
    }

    public static void send(Request request) {
        CHANNEL.sendToServer(packet(request.encode()));
    }

    public static View poll() {
        var bytes = RESPONSE.getAndSet(null);
        if (bytes == null) return null;
        try {
            return View.decode(bytes);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static FMLProxyPacket packet(byte[] bytes) {
        return new FMLProxyPacket(Unpooled.wrappedBuffer(bytes), PanelProtocol.CHANNEL);
    }

    private static byte[] copy(FMLProxyPacket packet) {
        var data = packet.payload();
        if (data.readableBytes() < 10 || data.readableBytes() > PanelProtocol.MAX_BYTES) return null;
        var bytes = new byte[data.readableBytes()];
        data.readBytes(bytes);
        return bytes;
    }

    @SubscribeEvent
    public void disconnected(ServerDisconnectionFromClientEvent event) {
        REQUESTS.remove(event.manager);
    }

    @SubscribeEvent
    public void request(ServerCustomPacketEvent event) {
        var bytes = copy(event.packet);
        if (bytes != null && event.manager.isChannelOpen())
            REQUESTS.computeIfAbsent(event.manager, ignored -> new Inbox()).packets.offer(bytes);
    }

    @SubscribeEvent
    public void response(ClientCustomPacketEvent event) {
        var bytes = copy(event.packet);
        if (bytes != null) RESPONSE.set(bytes);
    }

    public static void tick(ChunkerServer runtime) {
        if (RELOAD.getAndSet(false) && runtime.server()
            .isSinglePlayer()) {
            try {
                runtime.reload();
            } catch (RuntimeException error) {
                Chunker.LOG.warn("Could not reload the integrated server settings", error);
            }
        }
        if (REQUESTS.isEmpty()) return;
        REQUESTS.keySet()
            .removeIf(manager -> !manager.isChannelOpen());
        int now = runtime.server()
            .getTickCounter();
        for (var player : runtime.server()
            .getConfigurationManager().playerEntityList) {
            if (player.playerNetServerHandler == null) continue;
            var manager = player.playerNetServerHandler.netManager;
            var inbox = REQUESTS.get(manager);
            if (inbox == null || now - inbox.nextTick < 0 || !manager.isChannelOpen()) continue;
            var bytes = inbox.packets.poll();
            if (bytes == null) continue;
            inbox.nextTick = now + 4;
            Request request;
            try {
                request = Request.decode(bytes);
            } catch (RuntimeException invalid) {
                continue;
            }
            try {
                var view = handle(runtime, player, request);
                CHANNEL.sendTo(packet(view.encode()), player);
            } catch (RuntimeException error) {
                Chunker.LOG.warn("Could not update the Chunker panel", error);
            }
        }
    }

    private static View handle(ChunkerServer runtime, EntityPlayerMP player, Request request) {
        boolean operator = runtime.command()
            .canCommandSenderUseCommand(player);
        Result result = Result.OK;
        if (request.action() != Action.STATUS) {
            try {
                result = operator ? execute(runtime, player, request) : Result.DENIED;
            } catch (CommandException | IllegalArgumentException error) {
                result = Result.INVALID;
            } catch (IOException | RuntimeException error) {
                Chunker.LOG.warn("Chunker panel action failed", error);
                result = Result.FAILED;
            }
        }
        var confirmation = result == Result.CONFIRM ? runtime.command()
            .confirmationId(player)
            .orElse(null) : null;
        if (result == Result.CONFIRM && confirmation == null) result = Result.CHANGED;
        var stats = operator ? runtime.statistics() : null;
        return new View(
            request.serial(),
            request.dimension(),
            result,
            confirmation,
            operator,
            runtime.settings()
                .mode(),
            runtime.settings()
                .radius(),
            runtime.mspt(),
            operator ? stats.previews() : 0,
            operator ? stats.generated() : 0,
            operator ? job(runtime, request.dimension()) : null);
    }

    private static Job job(ChunkerServer runtime, int dimension) {
        for (var progress : runtime.tasks()
            .progress()) {
            if (progress.selection()
                .dimension() == dimension) return Job.from(progress);
        }
        return null;
    }

    private static Result execute(ChunkerServer runtime, EntityPlayerMP player, Request request) throws IOException {
        var command = runtime.command();
        var action = request.action();
        String dimension = Integer.toString(request.dimension());
        switch (action) {
            case START -> {
                return switch (command.startSelection(player, request.selection())) {
                    case STARTED -> Result.STARTED;
                    case CONFIRM -> Result.CONFIRM;
                    case EXISTS -> Result.EXISTS;
                };
            }
            case CONFIRM -> {
                if (command.confirmationId(player)
                    .filter(request.token()::equals)
                    .isEmpty()) return Result.CHANGED;
                command.processCommand(player, new String[] { "confirm" });
            }
            case DISMISS -> {
                return command.dismissConfirmation(player, request.token()) ? Result.OK : Result.CHANGED;
            }
            case PAUSE, RESUME, CANCEL, LIMIT -> {
                var job = job(runtime, request.dimension());
                if (job == null || !job.id()
                    .equals(request.token())) return Result.CHANGED;
                if (action == Action.LIMIT) {
                    command.limitSelection(
                        player,
                        job.selection()
                            .limit(request.value()));
                } else {
                    command.processCommand(player, new String[] { action.name(), dimension });
                    if (action == Action.CANCEL) return Result.CONFIRM;
                }
            }
            case PREVIEW, REAL, OFF -> command.processCommand(player, new String[] { "auto", action.name() });
            case RADIUS -> command
                .processCommand(player, new String[] { "auto", "radius", Integer.toString(request.value()) });
            case STATUS -> throw new IllegalArgumentException("Expected a control action");
        }
        return Result.UPDATED;
    }
}
