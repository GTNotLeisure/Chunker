package dev.chunker.config;

import java.io.File;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;

import com.gtnewhorizon.gtnhlib.config.Config;
import com.gtnewhorizon.gtnhlib.config.ConfigurationManager;

import dev.chunker.Chunker;
import dev.chunker.config.Settings.Mode;

@Config(modid = Chunker.ID, category = "")
public class ChunkerConfig {

    @Config.LangKey("chunker.config.client")
    private static final Client client = new Client();

    @Config.LangKey("chunker.config.terrain")
    private static final Terrain terrain = new Terrain();

    @Config.LangKey("chunker.config.performance")
    private static final Performance performance = new Performance();

    @Config.LangKey("chunker.config.network")
    private static final Network network = new Network();

    @Config.LangKey("chunker.config.tasks")
    private static final Tasks tasks = new Tasks();

    private ChunkerConfig() {}

    private static class Client {

        @Config.LangKey("chunker.config.receiveRemote")
        @Config.Comment("Request distant terrain on multiplayer servers.")
        @Config.DefaultBoolean(false)
        @Config.Reloadable(Chunker.ID)
        private boolean receiveRemote;
    }

    private static class Terrain {

        @Config.LangKey("chunker.config.mode")
        @Config.Comment("Real generation (real) creates and saves chunks. Use preview for sampling or off to stop streaming.")
        @Config.DefaultString("real")
        @Config.Reloadable(Chunker.ID)
        private String mode;

        @Config.LangKey("chunker.config.radius")
        @Config.Comment("Maximum automatic radius in chunks, capped by the client.")
        @Config.DefaultInt(128)
        @Config.RangeInt(min = 1, max = 512)
        @Config.Reloadable(Chunker.ID)
        private int radius;
    }

    private static class Performance {

        @Config.LangKey("chunker.config.msptLimit")
        @Config.Comment("Suspend new work above this mean tick time in milliseconds.")
        @Config.DefaultInt(55)
        @Config.RangeInt(min = 10, max = 1000)
        @Config.Reloadable(Chunker.ID)
        private int msptLimit;

        @Config.LangKey("chunker.config.workMillis")
        @Config.Comment("Maximum adaptive terrain work budget per tick in milliseconds. Reduce this to prioritize normal ticks.")
        @Config.DefaultInt(36)
        @Config.RangeInt(min = 1, max = 100)
        @Config.Reloadable(Chunker.ID)
        private int workMillis;

        @Config.LangKey("chunker.config.chunksPerTick")
        @Config.Comment("Shared per-tick limit for manual and automatic work.")
        @Config.DefaultInt(32)
        @Config.RangeInt(min = 1, max = 128)
        @Config.Reloadable(Chunker.ID)
        private int chunksPerTick;
    }

    private static class Network {

        @Config.LangKey("chunker.config.sendPerTick")
        @Config.Comment("Maximum terrain frames per player per tick.")
        @Config.DefaultInt(32)
        @Config.RangeInt(min = 1, max = 32)
        @Config.Reloadable(Chunker.ID)
        private int sendPerTick;

        @Config.LangKey("chunker.config.bytesPerTick")
        @Config.Comment("Compressed payload budget per player per tick.")
        @Config.DefaultInt(163840)
        @Config.RangeInt(min = 1024, max = 1048576)
        @Config.Reloadable(Chunker.ID)
        private int bytesPerTick;

        @Config.LangKey("chunker.config.queueSize")
        @Config.Comment("Bound on terrain frames awaiting ingestion per player.")
        @Config.DefaultInt(64)
        @Config.RangeInt(min = 2, max = 64)
        @Config.Reloadable(Chunker.ID)
        private int queueSize;
    }

    private static class Tasks {

        @Config.LangKey("chunker.config.updateSeconds")
        @Config.Comment("Seconds between progress reports.")
        @Config.DefaultInt(10)
        @Config.RangeInt(min = 1, max = 3600)
        @Config.Reloadable(Chunker.ID)
        private int updateSeconds;

        @Config.LangKey("chunker.config.resumeOnStart")
        @Config.Comment("Resume tasks that were running when the server stopped.")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(Chunker.ID)
        private boolean resumeOnStart;
    }

    public static synchronized File register() {
        ConfigurationManager.registerConfig(ChunkerConfig.class);
        return ConfigurationManager.getConfig(ChunkerConfig.class)
            .getConfigFile();
    }

    public static synchronized Settings load(File file) {
        var config = reload(file);
        Mode mode;
        try {
            mode = Mode.valueOf(
                terrain.mode.strip()
                    .toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            Chunker.LOG.warn("Unknown terrain mode '{}'. Disabling automatic terrain.", terrain.mode);
            mode = Mode.OFF;
        }
        String normalized = mode.name()
            .toLowerCase(Locale.ROOT);
        if (!normalized.equals(terrain.mode)) {
            terrain.mode = normalized;
            ConfigurationManager.save(ChunkerConfig.class);
        } else if (config.hasChanged()) {
            config.save();
        }
        return new Settings(
            mode,
            terrain.radius,
            performance.msptLimit,
            performance.workMillis,
            performance.chunksPerTick,
            network.sendPerTick,
            network.bytesPerTick,
            network.queueSize,
            tasks.updateSeconds,
            tasks.resumeOnStart,
            client.receiveRemote);
    }

    public static synchronized void save(File file, Map<String, Map<String, String>> edits) {
        var config = reload(file);
        edits.forEach((category, values) -> values.forEach((key, value) -> {
            if (!config.hasKey(category, key))
                throw new IllegalArgumentException("Unknown setting " + category + "." + key);
            config.getCategory(category)
                .get(key)
                .set(value);
        }));
        config.save();
    }

    private static Configuration reload(File file) {
        var config = ConfigurationManager.getConfig(ChunkerConfig.class);
        if (!config.getConfigFile()
            .equals(file)) throw new IllegalArgumentException("Unexpected configuration " + file);
        // Forge merges a reload into its cached categories. Deleted keys must return to their annotated defaults.
        if (!config.isChild) {
            for (var name : config.getCategoryNames()) {
                config.getCategory(name)
                    .values()
                    .forEach(Property::setToDefault);
            }
        }
        ConfigurationManager.reloadConfig(ChunkerConfig.class, Chunker.ID);
        // GTNHLib's enum parser falls back to the default on invalid input. Unknown modes must disable streaming.
        config.getCategory("terrain")
            .get("mode")
            .setValidValues(
                Arrays.stream(Mode.values())
                    .map(
                        mode -> mode.name()
                            .toLowerCase(Locale.ROOT))
                    .toArray(String[]::new));
        return config;
    }
}
