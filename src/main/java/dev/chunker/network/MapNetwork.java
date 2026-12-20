package dev.chunker.network;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLEventChannel;
import cpw.mods.fml.common.network.FMLNetworkEvent.ServerCustomPacketEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.ServerDisconnectionFromClientEvent;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;

public class MapNetwork {

    public static final String CHANNEL = "chunker:map";
    private static final FMLEventChannel NETWORK = NetworkRegistry.INSTANCE.newEventDrivenChannel(CHANNEL);
    private static final Map<NetworkManager, MapPacket> INBOX = new ConcurrentHashMap<>();

    private MapNetwork() {}

    public static void initialize() {
        var listener = new MapNetwork();
        NETWORK.register(listener);
        FMLCommonHandler.instance()
            .bus()
            .register(listener);
    }

    public static void registerClient(Object listener) {
        NETWORK.register(listener);
    }

    @SubscribeEvent
    public void receive(ServerCustomPacketEvent event) {
        if (!(event.handler instanceof NetHandlerPlayServer handler) || !handler.netManager.isChannelOpen()) return;
        var request = MapPacket.read(event.packet.payload(), false);
        if (request == null) return;
        INBOX.merge(handler.netManager, request, MapNetwork::merge);
        if (!handler.netManager.isChannelOpen()) INBOX.remove(handler.netManager);
    }

    private static MapPacket merge(MapPacket previous, MapPacket incoming) {
        // Only one region is offered at a time, so a heartbeat (ACK) must not overwrite a pending reply.
        return switch (incoming.kind()) {
            case STOP, SUBSCRIBE, FOLLOW -> incoming;
            default -> previous.kind() == MapPacket.Kind.ACK ? incoming : previous;
        };
    }

    @SubscribeEvent
    public void disconnect(ServerDisconnectionFromClientEvent event) {
        INBOX.remove(event.manager);
    }

    public static MapPacket poll(NetworkManager connection) {
        return INBOX.remove(connection);
    }

    public static void clear() {
        INBOX.clear();
    }

    public static void send(EntityPlayerMP player, MapPacket packet) {
        NETWORK.sendTo(new FMLProxyPacket(packet.encode(), CHANNEL), player);
    }

    public static void request(MapPacket packet) {
        NETWORK.sendToServer(new FMLProxyPacket(packet.encode(), CHANNEL));
    }
}
