package dev.chunker.network;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLEventChannel;
import cpw.mods.fml.common.network.FMLNetworkEvent.CustomPacketRegistrationEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.ServerCustomPacketEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.ServerDisconnectionFromClientEvent;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import cpw.mods.fml.relauncher.Side;
import dev.chunker.network.Protocol.Request;
import io.netty.buffer.Unpooled;
import io.netty.util.AttributeKey;

public class TerrainNetwork {

    private static final AttributeKey<Boolean> CLIENT_PRESENT = new AttributeKey<>("chunker:client");
    private final FMLEventChannel channel = NetworkRegistry.INSTANCE.newEventDrivenChannel(Protocol.CHANNEL);
    private final Map<NetworkManager, Updates> requests = new ConcurrentHashMap<>();

    // Retain both the smallest radius seen and the latest request so a temporary radius drop is
    // processed before restoring the larger radius, accounting for any frames discarded during the drop.
    private record Updates(Request minimum, Request latest) {

        private Updates append(Updates incoming) {
            var next = incoming.latest();
            if (next.session() != latest.session() || next.dimension() != latest.dimension()
                || minimum.radius() == 0
                || next.radius() <= minimum.radius()) return incoming;
            return new Updates(minimum, next);
        }
    }

    public TerrainNetwork() {
        channel.register(this);
        FMLCommonHandler.instance()
            .bus()
            .register(this);
    }

    public void registerClient(Object listener) {
        channel.register(listener);
    }

    @SubscribeEvent
    public void registration(CustomPacketRegistrationEvent<?> event) {
        if (event.side == Side.SERVER && event.registrations.contains(Protocol.CHANNEL)) event.manager.channel()
            .attr(CLIENT_PRESENT)
            .set("REGISTER".equals(event.operation));
    }

    /**
     * Returns whether the player's client has Chunker installed. Server-only installations use this
     * to render command replies on the server for players without the client language files.
     */
    public static boolean hasClient(EntityPlayerMP player) {
        if (player.playerNetServerHandler == null) return false;
        var connection = player.playerNetServerHandler.netManager;
        return connection != null && (connection.isLocalChannel() || Boolean.TRUE.equals(
            connection.channel()
                .attr(CLIENT_PRESENT)
                .get()));
    }

    @SubscribeEvent
    public void receive(ServerCustomPacketEvent event) {
        var data = event.packet.payload();
        if (data.readableBytes() != Protocol.REQUEST_BYTES || !(event.handler instanceof NetHandlerPlayServer handler))
            return;
        byte[] bytes = new byte[Protocol.REQUEST_BYTES];
        data.readBytes(bytes);
        var request = Request.read(bytes);
        var manager = handler.netManager;
        if (request == null || !manager.isChannelOpen()) return;
        requests.merge(manager, new Updates(request, request), Updates::append);
        // A disconnect can remove the previous entry while this packet is being decoded.
        if (!manager.isChannelOpen()) requests.remove(manager);
    }

    public Request poll(NetworkManager manager) {
        var updates = requests.remove(manager);
        if (updates == null) return null;
        if (updates.minimum() != updates.latest()) {
            // Re-queue the latest request for the next tick so the larger radius is restored unless a newer request
            // arrives first.
            var latest = updates.latest();
            requests.putIfAbsent(manager, new Updates(latest, latest));
            if (!manager.isChannelOpen()) requests.remove(manager);
        }
        return updates.minimum();
    }

    @SubscribeEvent
    public void disconnected(ServerDisconnectionFromClientEvent event) {
        requests.remove(event.manager);
    }

    public void clear() {
        requests.clear();
    }

    public void send(EntityPlayerMP player, byte[] packet) {
        channel.sendTo(new FMLProxyPacket(Unpooled.wrappedBuffer(packet), Protocol.CHANNEL), player);
    }

    public void request(Request request) {
        channel.sendToServer(new FMLProxyPacket(Unpooled.wrappedBuffer(request.encode()), Protocol.CHANNEL));
    }
}
