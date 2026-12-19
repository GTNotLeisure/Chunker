package dev.chunker.client;

public class NearTerrain {

    private static Thread collecting;

    private NearTerrain() {}

    public static void begin() {
        collecting = Thread.currentThread();
    }

    public static void end() {
        collecting = null;
    }

    public static boolean collecting() {
        return collecting == Thread.currentThread();
    }

    public interface Visibility {

        boolean isSectionVisible(int x, int y, int z);
    }

    public interface Section {

        int BLOCK_GEOMETRY = 1;

        int getVisualsServiceFlags();

        int getChunkX();

        int getChunkY();

        int getChunkZ();

        boolean isBuilt();

        boolean isDisposed();

        boolean chunker$occludes(Visibility visibility, long frame);
    }
}
