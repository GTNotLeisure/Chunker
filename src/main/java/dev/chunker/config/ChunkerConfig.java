package dev.chunker.config;

import java.io.File;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;

import com.gtnewhorizon.gtnhlib.config.Config;
import com.gtnewhorizon.gtnhlib.config.ConfigurationManager;

import cpw.mods.fml.common.Loader;
import dev.chunker.Chunker;
import dev.chunker.config.Settings.Mode;

@Config(modid = Chunker.ID, category = "")
public class ChunkerConfig {

    @Config.LangKey("chunker.config.client")
    private static final Client client = new Client();

    @Config.LangKey("chunker.config.terrain")
    private static final Terrain terrain = new Terrain();

    @Config.LangKey("chunker.config.maps")
    private static final Maps maps = new Maps();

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

    private static class Maps {

        @Config.LangKey("chunker.config.receiveMap")
        @Config.Comment("Accept surface data for supported map mods from compatible servers and hosted worlds.")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(Chunker.ID)
        private boolean receiveMap;

        @Config.LangKey("chunker.config.renderPerTick")
        @Config.Comment("Maximum map chunks processed per client tick.")
        @Config.DefaultInt(32)
        @Config.RangeInt(min = 1, max = 128)
        @Config.Reloadable(Chunker.ID)
        private int renderPerTick;

        @Config.LangKey("chunker.config.overwriteMap")
        @Config.Comment("Allow map scans and live updates to replace areas already mapped or changed by map mods.")
        @Config.DefaultBoolean(false)
        @Config.Reloadable(Chunker.ID)
        private boolean overwriteMap;

        @Config.LangKey("chunker.config.refreshMap")
        @Config.Comment("Accept ongoing surface updates for loaded areas. Disabling this still allows saved chunk scans.")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(Chunker.ID)
        private boolean refreshMap;

        @Config.LangKey("chunker.config.maps.enabled")
        @Config.Comment("Share saved surfaces and loaded areas in each player's current dimension, including builds.")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(Chunker.ID)
        private boolean enabled;

        @Config.LangKey("chunker.config.maps.operatorsOnly")
        @Config.Comment("Restrict map synchronization to players allowed to run /chunker.")
        @Config.DefaultBoolean(false)
        @Config.Reloadable(Chunker.ID)
        private boolean operatorsOnly;

        @Config.LangKey("chunker.config.maps.sendPerTick")
        @Config.Comment("Maximum map chunks sent per player per server tick.")
        @Config.DefaultInt(32)
        @Config.RangeInt(min = 1, max = 128)
        @Config.Reloadable(Chunker.ID)
        private int sendPerTick;

        @Config.LangKey("chunker.config.maps.bytesPerTick")
        @Config.Comment("Maximum map payload bytes sent per player per server tick.")
        @Config.DefaultInt(65536)
        @Config.RangeInt(min = 4096, max = 1048576)
        @Config.Reloadable(Chunker.ID)
        private int bytesPerTick;

        @Config.LangKey("chunker.config.maps.refreshSeconds")
        @Config.Comment("Seconds between loaded surface scans. Set to zero to disable ongoing updates.")
        @Config.DefaultInt(10)
        @Config.RangeInt(min = 0, max = 3600)
        @Config.Reloadable(Chunker.ID)
        private int refreshSeconds;

        @Config.LangKey("chunker.config.maps.refreshPerTick")
        @Config.Comment("Maximum loaded chunks sampled per server tick across all dimensions.")
        @Config.DefaultInt(8)
        @Config.RangeInt(min = 1, max = 64)
        @Config.Reloadable(Chunker.ID)
        private int refreshPerTick;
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

        @Config.LangKey("chunker.config.tpsProtection")
        @Config.Comment("Enforce TPS and MSPT limits. Disabling protection keeps the work and step caps.")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(Chunker.ID)
        private boolean tpsProtection;

        @Config.LangKey("chunker.config.targetTPS")
        @Config.Comment("Target server tick rate for scheduling new work.")
        @Config.DefaultInt(20)
        @Config.RangeInt(min = 1, max = 20)
        @Config.Reloadable(Chunker.ID)
        private int targetTPS;

        @Config.LangKey("chunker.config.minTPS")
        @Config.Comment("Suspend new work below this measured tick rate. Must not exceed targetTPS.")
        @Config.DefaultInt(18)
        @Config.RangeInt(min = 1, max = 20)
        @Config.Reloadable(Chunker.ID)
        private int minTPS;

        @Config.LangKey("chunker.config.adaptiveBudget")
        @Config.Comment("Adjust the work allowance to tick load while TPS protection is enabled.")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(Chunker.ID)
        private boolean adaptiveBudget;

        @Config.LangKey("chunker.config.reserveMillis")
        @Config.Comment("Milliseconds of headroom for adaptive scheduling.")
        @Config.DefaultInt(2)
        @Config.RangeInt(min = 0, max = 49)
        @Config.Reloadable(Chunker.ID)
        private int reserveMillis;

        @Config.LangKey("chunker.config.recoveryMillis")
        @Config.Comment("Maximum adaptive allowance increase per tick in milliseconds.")
        @Config.DefaultInt(2)
        @Config.RangeInt(min = 1, max = 100)
        @Config.Reloadable(Chunker.ID)
        private int recoveryMillis;

        @Config.LangKey("chunker.config.msptLimit")
        @Config.Comment("Suspend new work when mean tick time reaches this limit with TPS protection enabled.")
        @Config.DefaultInt(55)
        @Config.RangeInt(min = 10, max = 1000)
        @Config.Reloadable(Chunker.ID)
        private int msptLimit;

        @Config.LangKey("chunker.config.workMillis")
        @Config.Comment("Set to 0 for automatic tick headroom, or 1-100 for a cap in ms. Zero uses 36 ms without adaptive TPS protection.")
        @Config.DefaultInt(0)
        @Config.RangeInt(min = 0, max = 100)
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
        // GTNHLib rewrites the file on registration, removing unrecognized legacy categories.
        var file = new File(
            Loader.instance()
                .getConfigDir(),
            Chunker.ID + ".cfg");
        if (file.isFile()) preserveMapRestrictions(new Configuration(file));
        ConfigurationManager.registerConfig(ChunkerConfig.class);
        return ConfigurationManager.getConfig(ChunkerConfig.class)
            .getConfigFile();
    }

    private static void preserveMapRestrictions(Configuration config) {
        boolean changed = restrict(config, "journeymap", "enabled", false);
        changed |= restrict(config, "journeymap", "operatorsOnly", true);
        changed |= restrict(config, "client", "receiveMap", false);
        changed |= restrict(config, "client", "refreshMap", false);
        if (changed) config.save();
    }

    private static boolean restrict(Configuration config, String category, String key, boolean restricted) {
        if (config.hasKey("maps", key) || !config.hasKey(category, key)) return false;
        if (config.getCategory(category)
            .get(key)
            .getBoolean(restricted) != restricted) return false;
        config.get("maps", key, restricted);
        return true;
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
        boolean invalidMinimum = performance.minTPS > performance.targetTPS;
        if (invalidMinimum) {
            Chunker.LOG.warn("Clamping minTPS {} to targetTPS {}", performance.minTPS, performance.targetTPS);
            performance.minTPS = performance.targetTPS;
        }
        if (invalidMinimum || !normalized.equals(terrain.mode)) {
            terrain.mode = normalized;
            ConfigurationManager.save(ChunkerConfig.class);
        } else if (config.hasChanged()) {
            config.save();
        }
        return new Settings(
            mode,
            terrain.radius,
            new TickPolicy(
                performance.tpsProtection,
                performance.targetTPS,
                performance.minTPS,
                performance.adaptiveBudget,
                performance.msptLimit,
                performance.workMillis,
                performance.chunksPerTick,
                performance.reserveMillis,
                performance.recoveryMillis),
            network.sendPerTick,
            network.bytesPerTick,
            network.queueSize,
            tasks.updateSeconds,
            tasks.resumeOnStart,
            client.receiveRemote,
            new MapPolicy(
                maps.enabled,
                maps.operatorsOnly,
                maps.sendPerTick,
                maps.bytesPerTick,
                maps.receiveMap,
                maps.renderPerTick,
                maps.overwriteMap,
                maps.refreshSeconds,
                maps.refreshPerTick,
                maps.refreshMap));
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
        // Forge merges reloaded files into cached categories, so reset properties first so removed keys revert to
        // defaults.
        if (!config.isChild) {
            for (var name : config.getCategoryNames()) {
                config.getCategory(name)
                    .values()
                    .forEach(Property::setToDefault);
            }
        }
        ConfigurationManager.reloadConfig(ChunkerConfig.class, Chunker.ID);
        // GTNHLib's enum parser falls back to the default on invalid values, so keep mode as a string and disable
        // streaming on unknown values.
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
