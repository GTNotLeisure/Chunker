package dev.chunker.config;

public record MapPolicy(boolean enabled, boolean operatorsOnly, int sendPerTick, int bytesPerTick, boolean receive,
    int renderPerTick, boolean overwrite, int refreshSeconds, int refreshPerTick, boolean refresh) {

    public MapPolicy() {
        this(true, false, 32, 65536, true, 32, false);
    }

    public MapPolicy(boolean enabled, boolean operatorsOnly, int sendPerTick, int bytesPerTick, boolean receive,
        int renderPerTick, boolean overwrite) {
        this(enabled, operatorsOnly, sendPerTick, bytesPerTick, receive, renderPerTick, overwrite, 10, 8, true);
    }
}
