package dev.chunker.client;

import net.minecraft.client.multiplayer.WorldClient;

public class RoxyCapture {

    private static WorldClient world;
    private static TerrainSink sink;
    private static int pending;
    private static boolean subscribed;

    private RoxyCapture() {}

    public static void attach(WorldClient current, TerrainSink capture) {
        world = current;
        sink = capture;
        pending = 0;
    }

    public static void detach() {
        world = null;
        sink = null;
        pending = 0;
        subscribed = false;
    }

    public static void subscribe(boolean active) {
        subscribed = active;
    }

    public static boolean subscribed() {
        return subscribed;
    }

    public static void pressure(int count) {
        pending = count;
    }

    public static int pending() {
        return pending;
    }

    public static TerrainSink forWorld(WorldClient current) {
        return current != null && current == world ? sink : null;
    }
}
