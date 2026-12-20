package dev.chunker.network;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLEventChannel;
import cpw.mods.fml.common.network.FMLNetworkEvent.ServerCustomPacketEvent;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import dev.chunker.Chunker;
import io.netty.buffer.Unpooled;

public class WorldIdentityNetwork {

    public static final String CHANNEL = "chunker:world";
    private static final int VERSION = 1;
    private static final int QUERY_BYTES = 1 + Long.BYTES;
    private static final int REPLY_BYTES = QUERY_BYTES + 2 * Long.BYTES;
    private static final FMLEventChannel NETWORK = NetworkRegistry.INSTANCE.newEventDrivenChannel(CHANNEL);
    private static volatile UUID world;

    private WorldIdentityNetwork() {}

    public static void initialize() {
        NETWORK.register(new WorldIdentityNetwork());
    }

    public static void open(Path root, boolean integrated) {
        var id = UUID.randomUUID();
        // Generate an identity for LAN guests, even though the local host uses Roxy's native save key.
        if (integrated) {
            world = id;
            return;
        }
        var path = root.resolve("chunker/world.id");
        try {
            if (Files.isSymbolicLink(path)) throw new IOException("World identity file cannot be a symbolic link");
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 64)
                    throw new IOException("Invalid world identity file");
                id = UUID.fromString(
                    Files.readString(path, StandardCharsets.UTF_8)
                        .strip());
            } else {
                Files.createDirectories(path.getParent());
                Files.writeString(path, id.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            }
        } catch (IOException | IllegalArgumentException error) {
            Chunker.LOG.warn("Using a temporary terrain cache identity for this server run", error);
        }
        world = id;
    }

    public static void close() {
        world = null;
    }

    public static void registerClient(Object listener) {
        NETWORK.register(listener);
    }

    public static void query(long serial) {
        var data = Unpooled.buffer(QUERY_BYTES)
            .writeByte(VERSION)
            .writeLong(serial);
        NETWORK.sendToServer(new FMLProxyPacket(data, CHANNEL));
    }

    @SubscribeEvent
    public void answer(ServerCustomPacketEvent event) {
        var id = world;
        var data = event.packet.payload();
        if (id == null || event.manager.isLocalChannel()
            || event.packet.getDispatcher() == null
            || data.readableBytes() != QUERY_BYTES
            || data.readByte() != VERSION) return;
        var reply = Unpooled.buffer(REPLY_BYTES)
            .writeByte(VERSION)
            .writeLong(data.readLong())
            .writeLong(id.getMostSignificantBits())
            .writeLong(id.getLeastSignificantBits());
        event.reply = new FMLProxyPacket(reply, CHANNEL);
        event.reply.setDispatcher(event.packet.getDispatcher());
    }

    public static UUID read(FMLProxyPacket packet, long serial) {
        var data = packet.payload();
        if (data.readableBytes() != REPLY_BYTES || data.readByte() != VERSION || data.readLong() != serial) return null;
        return new UUID(data.readLong(), data.readLong());
    }
}
