package dev.chunker.config;

import java.io.File;
import java.util.Map;

public record Settings(Mode mode, int radius, int msptLimit, int workMillis, int chunksPerTick, int sendPerTick,
    int bytesPerTick, int queueSize, int updateSeconds, boolean resumeOnStart, boolean receiveRemote) {

    public enum Mode {
        PREVIEW,
        REAL,
        OFF
    }

    public static Settings load(File file) {
        return ChunkerConfig.load(file);
    }

    public static void set(File file, String category, String key, String value) {
        ChunkerConfig.save(file, Map.of(category, Map.of(key, value)));
    }
}
