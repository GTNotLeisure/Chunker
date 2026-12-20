package dev.chunker.client;

import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.network.NetworkManager;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent.ClientCustomPacketEvent;
import dev.chunker.Chunker;
import dev.chunker.network.WorldIdentityNetwork;

public class ClientWorldIdentity {

    private static volatile NetworkManager advertised;
    private static volatile Lookup current;
    private static long serial;

    private static class Lookup {

        private final NetworkManager connection;
        private final WorldClient world;
        private final long query = ++serial;
        private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        private volatile UUID reply;
        private volatile UUID selected;

        private Lookup(NetworkManager connection, WorldClient world) {
            this.connection = connection;
            this.world = world;
        }
    }

    private ClientWorldIdentity() {}

    public static void initialize() {
        WorldIdentityNetwork.registerClient(new ClientWorldIdentity());
    }

    public static void advertise(NetworkManager manager, boolean supported) {
        if (supported) advertised = manager;
        else if (advertised == manager) advertised = null;
    }

    public static void retain(NetworkManager connection, WorldClient world) {
        var lookup = current;
        if (lookup != null && (lookup.connection != connection || lookup.world != world)) current = null;
    }

    @SubscribeEvent
    public void receive(ClientCustomPacketEvent event) {
        var lookup = current;
        if (lookup == null || event.manager != lookup.connection) return;
        var reply = WorldIdentityNetwork.read(event.packet, lookup.query);
        if (reply != null) lookup.reply = reply;
    }

    /**
     * Checks whether the server's world identity has been resolved before a client renderer opens
     * its cache, without blocking the render thread.
     */
    public static boolean ready() {
        var game = Minecraft.getMinecraft();
        var handler = game.getNetHandler();
        var manager = handler == null ? null : handler.getNetworkManager();
        retain(manager, game.theWorld);
        if (manager == null || manager.isLocalChannel() || game.isIntegratedServerRunning()) return true;
        var lookup = current;
        if (lookup == null) {
            if (manager != advertised) return true;
            lookup = new Lookup(manager, game.theWorld);
            current = lookup;
            try {
                WorldIdentityNetwork.query(lookup.query);
            } catch (RuntimeException error) {
                lookup.selected = UUID.randomUUID();
                Chunker.LOG.warn("World identity unavailable. Using a separate temporary terrain cache.", error);
            }
        }
        // Keep the chosen identity fixed across shader and resource reloads, even if a late reply arrives later.
        if (lookup.selected != null) return true;
        lookup.selected = lookup.reply;
        if (lookup.selected != null) return true;
        if (System.nanoTime() - lookup.deadline < 0) return false;
        lookup.selected = UUID.randomUUID();
        Chunker.LOG.warn("World identity timed out. Using a separate temporary terrain cache.");
        return true;
    }

    public static UUID identity(WorldClient world) {
        var lookup = current;
        return lookup == null || lookup.world != world ? null : lookup.selected;
    }

    public static boolean pending(WorldClient world) {
        return advertised != null && identity(world) == null;
    }

    public static boolean supported(NetworkManager manager) {
        return manager != null && manager == advertised && !manager.isLocalChannel();
    }

    public static byte[] scope(WorldClient world, byte[] address) {
        var id = identity(world);
        if (id == null) return address;
        return ByteBuffer.allocate(16 + address.length)
            .putLong(id.getMostSignificantBits())
            .putLong(id.getLeastSignificantBits())
            .put(address)
            .array();
    }
}
