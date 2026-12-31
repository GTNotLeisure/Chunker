package dev.chunker.command;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraftforge.common.DimensionManager;

import dev.chunker.Chunker;
import dev.chunker.area.Selection;
import dev.chunker.area.Shape;
import dev.chunker.area.Traversal;
import dev.chunker.config.Settings.Mode;
import dev.chunker.config.TickPolicy;
import dev.chunker.network.TerrainNetwork;
import dev.chunker.server.ChunkAccess;
import dev.chunker.server.ChunkerServer;
import dev.chunker.task.GenerationTask.Progress;
import dev.chunker.task.GenerationTask.State;

public class ChunkerCommand extends CommandBase {

    private static final List<String> ACTIONS = List.of(
        "start",
        "pause",
        "continue",
        "cancel",
        "confirm",
        "progress",
        "help",
        "reload",
        "silent",
        "quiet",
        "debug",
        "tps",
        "performance",
        "auto",
        "map",
        "trim");
    private static final List<String> MAP_ACTIONS = List
        .of("status", "on", "off", "operatorsOnly", "sendPerTick", "bytesPerTick", "refreshSeconds", "refreshPerTick");
    private static final List<String> TARGETED = List.of("world", "start", "pause", "continue", "cancel", "progress");
    private static final List<PerformanceOption> PERFORMANCE = List.of(
        new PerformanceOption("tpsProtection", TickPolicy::tpsProtection),
        new PerformanceOption("targetTPS", TickPolicy::targetTPS, 1, 20),
        new PerformanceOption("minTPS", TickPolicy::minTPS, 1, 20),
        new PerformanceOption("adaptiveBudget", TickPolicy::adaptiveBudget),
        new PerformanceOption("msptLimit", TickPolicy::msptLimit, 10, 1000),
        new PerformanceOption("workMillis", TickPolicy::workMillis, 0, 100),
        new PerformanceOption("chunksPerTick", TickPolicy::chunksPerTick, 1, 128),
        new PerformanceOption("reserveMillis", TickPolicy::reserveMillis, 0, 49),
        new PerformanceOption("recoveryMillis", TickPolicy::recoveryMillis, 1, 100));

    private record PerformanceOption(String key, Function<TickPolicy, ?> read, int min, int max) {

        private PerformanceOption(String key, Function<TickPolicy, Boolean> read) {
            this(key, read, 0, 0);
        }

        private boolean toggle() {
            return min == max;
        }

        private String parse(ICommandSender sender, String argument, TickPolicy policy) {
            if (toggle()) return parseToggle(key, argument);
            if ("workMillis".equals(key) && "auto".equalsIgnoreCase(argument)) return "0";
            int value = parseIntBounded(sender, argument, min, max);
            if ("minTPS".equals(key) && value > policy.targetTPS()
                || "targetTPS".equals(key) && value < policy.minTPS())
                throw new CommandException("chunker.performance.order");
            return Integer.toString(value);
        }
    }

    private final ChunkerServer runtime;
    private final Map<String, Selection> selections = new HashMap<>();
    private final Map<String, Confirmation> pending = new HashMap<>();
    private final Map<Integer, String> owners = new HashMap<>();
    private boolean silent;

    public enum StartResult {
        STARTED,
        CONFIRM,
        EXISTS
    }

    private record Confirmation(UUID id, long expires, List<Selection> starts, List<UUID> cancellations) {

        private Confirmation(List<Selection> starts, List<UUID> cancellations) {
            this(UUID.randomUUID(), System.nanoTime() + TimeUnit.SECONDS.toNanos(30), starts, cancellations);
        }

        private boolean expired() {
            return System.nanoTime() - expires >= 0;
        }
    }

    public ChunkerCommand(ChunkerServer runtime) {
        this.runtime = runtime;
    }

    @Override
    public String getCommandName() {
        return "chunker";
    }

    @Override
    public List<String> getCommandAliases() {
        return List.of("chunky");
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/chunker help";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        var server = runtime.server();
        return sender == server
            || (server.isSinglePlayer() && sender instanceof EntityPlayer
                && sender.getCommandSenderName()
                    .equals(server.getServerOwner()))
            || super.canCommandSenderUseCommand(sender);
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        try {
            handle(sender, args);
        } catch (CommandException error) {
            throw localizedError(sender, error);
        } catch (IllegalArgumentException error) {
            throw localizedError(sender, Selections.usage());
        } catch (IOException | IllegalStateException error) {
            Chunker.LOG.error("Chunker command failed", error);
            throw localizedError(sender, new CommandException("chunker.failed", error.getMessage()));
        }
    }

    private void handle(ICommandSender sender, String[] args) throws IOException {
        String key = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        String owner = sender.getCommandSenderName();
        int dim = sender instanceof EntityPlayer player ? player.dimension : 0;
        var current = selections.computeIfAbsent(owner, ignored -> Selection.defaults(dim));
        if (Selections.EDITS.contains(key)) {
            var next = Selections.edit(sender, current, args);
            if ("limit".equals(key)) limitSelection(sender, next);
            else if (!"selection".equals(key)) select(owner, next);
            describe(sender, next);
            return;
        }
        switch (key) {
            case "start" -> requestStart(
                sender,
                Selections.start(current, args),
                args.length > 1 && "*".equals(args[1]));
            case "pause", "continue", "resume", "cancel", "progress" -> control(sender, key, args);
            case "confirm" -> {
                Selections.require(args, 1, 1);
                var confirmation = pending.remove(owner);
                if (confirmation == null || confirmation.expired()) throw new CommandException("chunker.expired");
                if (!confirmation.starts()
                    .isEmpty()) start(sender, confirmation.starts());
                else {
                    int count = 0;
                    for (var entry : runtime.tasks()
                        .progress()) {
                        if (confirmation.cancellations()
                            .contains(entry.id())
                            && runtime.tasks()
                                .cancel(
                                    entry.selection()
                                        .dimension()))
                            count++;
                    }
                    message(sender, "changed", count);
                }
            }
            case "auto" -> automatic(sender, args);
            case "map" -> map(sender, args);
            case "tps", "performance" -> performance(sender, args);
            case "silent" -> {
                Selections.require(args, 1, 2);
                silent = args.length == 1 ? !silent : parseBoolean(sender, args[1]);
                message(sender, "silent", silent);
            }
            case "quiet" -> {
                Selections.require(args, 2, 2);
                int seconds = parseIntBounded(sender, args[1], 1, 3600);
                runtime.configure("updateSeconds", Integer.toString(seconds));
                message(sender, "quiet", seconds);
            }
            case "reload" -> {
                Selections.require(args, 1, 1);
                runtime.reload();
                message(sender, "reload");
                status(sender);
            }
            case "debug", "status" -> status(sender);
            case "trim" -> message(sender, "trim");
            case "help" -> {
                for (String section : List.of("area", "tasks", "control", "terrain", "map", "performance", "files"))
                    message(sender, "help." + section);
            }
            default -> throw Selections.usage();
        }
    }

    private static String parseToggle(String key, String argument) {
        return switch (argument.toLowerCase(Locale.ROOT)) {
            case "on", "true" -> "true";
            case "off", "false" -> "false";
            default -> throw new CommandException("chunker.performance.boolean", key);
        };
    }

    private void map(ICommandSender sender, String[] args) {
        if (args.length > 3) throw new WrongUsageException("chunker.map.usage");
        String action = args.length == 1 ? "status"
            : MAP_ACTIONS.stream()
                .filter(name -> name.equalsIgnoreCase(args[1]))
                .findFirst()
                .orElseThrow(() -> new WrongUsageException("chunker.map.usage"));
        if (args.length == 3) {
            String value = switch (action) {
                case "operatorsOnly" -> parseToggle(action, args[2]);
                case "sendPerTick" -> Integer.toString(parseIntBounded(sender, args[2], 1, 128));
                case "bytesPerTick" -> Integer.toString(parseIntBounded(sender, args[2], 4096, 1048576));
                case "refreshSeconds" -> Integer.toString(parseIntBounded(sender, args[2], 0, 3600));
                case "refreshPerTick" -> Integer.toString(parseIntBounded(sender, args[2], 1, 64));
                default -> throw new WrongUsageException("chunker.map.usage");
            };
            runtime.configureMap(action, value);
        } else if ("on".equals(action) || "off".equals(action)) {
            runtime.configureMap("enabled", Boolean.toString("on".equals(action)));
        }
        var policy = runtime.settings()
            .map();
        message(
            sender,
            "map.status",
            policy.enabled(),
            policy.operatorsOnly(),
            policy.sendPerTick(),
            policy.bytesPerTick(),
            policy.refreshSeconds(),
            policy.refreshPerTick(),
            runtime.mapPlayers(),
            runtime.mapSent());
    }

    private void performance(ICommandSender sender, String[] args) {
        var policy = runtime.settings()
            .performance();
        if (args.length == 1) {
            message(sender, "performance.status", decimal(runtime.tps()), decimal(runtime.mspt()));
            message(sender, "performance.budget", decimal(runtime.budgetMillis()));
            for (var option : PERFORMANCE) message(
                sender,
                "performance.value",
                option.key(),
                option.read()
                    .apply(policy));
            return;
        }
        if (args.length > 3) throw new WrongUsageException("chunker.performance.usage");
        var option = PERFORMANCE.stream()
            .filter(
                candidate -> candidate.key()
                    .equalsIgnoreCase(args[1]))
            .findFirst()
            .orElseThrow(() -> new WrongUsageException("chunker.performance.usage"));
        if (args.length == 3) {
            runtime.configure(option.key(), option.parse(sender, args[2], policy));
            policy = runtime.settings()
                .performance();
        }
        message(
            sender,
            "performance.value",
            option.key(),
            option.read()
                .apply(policy));
    }

    private void automatic(ICommandSender sender, String[] args) {
        Selections.require(args, 1, 3);
        if (args.length == 2) {
            var mode = Mode.valueOf(args[1].toUpperCase(Locale.ROOT));
            runtime.configure(
                "mode",
                mode.name()
                    .toLowerCase(Locale.ROOT));
        } else if (args.length == 3) {
            if (!"radius".equalsIgnoreCase(args[1])) throw Selections.usage();
            runtime.configure("radius", Integer.toString(parseIntBounded(sender, args[2], 1, 512)));
        }
        status(sender);
    }

    private void select(String owner, Selection selection) {
        selections.put(owner, selection);
        pending.remove(owner);
    }

    public void limitSelection(ICommandSender sender, Selection selection) throws IOException {
        if (!canCommandSenderUseCommand(sender)) throw new CommandException("commands.generic.permission");
        runtime.tasks()
            .limit(selection.dimension(), selection.limit());
        select(sender.getCommandSenderName(), selection);
    }

    /**
     * Starts a complete selection using the same permission and confirmation checks as a chat
     * command.
     */
    public StartResult startSelection(ICommandSender sender, Selection selection) throws IOException {
        if (!canCommandSenderUseCommand(sender)) throw new CommandException("commands.generic.permission");
        return requestStart(sender, selection, false);
    }

    public Optional<UUID> confirmationId(ICommandSender sender) {
        return Optional.ofNullable(pending.get(sender.getCommandSenderName()))
            .filter(confirmation -> !confirmation.expired())
            .map(Confirmation::id);
    }

    public boolean dismissConfirmation(ICommandSender sender, UUID token) {
        String owner = sender.getCommandSenderName();
        var current = pending.get(owner);
        return current != null && current.id()
            .equals(token) && pending.remove(owner, current);
    }

    private StartResult requestStart(ICommandSender sender, Selection area, boolean all) throws IOException {
        String owner = sender.getCommandSenderName();
        select(owner, area);
        var targets = all ? Arrays.stream(DimensionManager.getWorlds())
            .map(world -> area.world(world.provider.dimensionId))
            .toList() : List.of(area);
        var available = new ArrayList<Selection>();
        for (var selection : targets) {
            int dimension = selection.dimension();
            if (runtime.tasks()
                .hasTask(dimension)) message(sender, "exists", dimension);
            else available.add(selection);
        }
        if (available.isEmpty()) return StartResult.EXISTS;
        var selected = available.getFirst();
        long size = selected.footprint()
            .size();
        if (size > 1_000_000L / available.size() && !Traversal.fileBased(selected.pattern())) {
            pending.put(owner, new Confirmation(List.copyOf(available), List.of()));
            message(sender, "confirm.start", size, available.size());
            return StartResult.CONFIRM;
        }
        return start(sender, available);
    }

    private StartResult start(ICommandSender sender, List<Selection> targets) throws IOException {
        var result = StartResult.EXISTS;
        for (Selection selection : targets) {
            int dimension = selection.dimension();
            loadDimension(dimension);
            if (runtime.tasks()
                .start(selection)) {
                if (sender instanceof EntityPlayer) owners.put(dimension, sender.getCommandSenderName());
                message(sender, "started", dimension);
                result = StartResult.STARTED;
            } else message(sender, "exists", dimension);
        }
        return result;
    }

    private void loadDimension(int dimension) {
        if (!DimensionManager.isDimensionRegistered(dimension) && DimensionManager.getWorld(dimension) == null)
            throw new CommandException("chunker.dimension", dimension);
        ChunkAccess.loadWorld(dimension);
    }

    private void control(ICommandSender sender, String action, String[] args) throws IOException {
        Selections.require(args, 1, 2);
        boolean all = args.length == 1 || args[1].equals("*");
        int dimension = all ? 0 : Selections.dimension(args[1]);
        if (!"progress".equals(action)) pending.remove(sender.getCommandSenderName());
        var tasks = runtime.tasks();
        var targets = tasks.progress()
            .stream()
            .filter(
                p -> all || p.selection()
                    .dimension() == dimension)
            .toList();
        if (targets.isEmpty()) {
            message(sender, "idle");
            return;
        }
        if ("cancel".equals(action)) {
            pending.put(
                sender.getCommandSenderName(),
                new Confirmation(
                    List.of(),
                    targets.stream()
                        .map(Progress::id)
                        .toList()));
            message(sender, "confirm.cancel", targets.size());
            return;
        }
        int count = 0;
        for (var entry : targets) {
            int dim = entry.selection()
                .dimension();
            switch (action) {
                case "progress" -> progress(sender, entry);
                case "pause" -> {
                    if (tasks.pause(dim)) count++;
                }
                default -> {
                    loadDimension(dim);
                    if (tasks.resume(dim)) {
                        if (sender instanceof EntityPlayer) owners.put(dim, sender.getCommandSenderName());
                        count++;
                    }
                }
            }
        }
        if (!"progress".equals(action)) message(sender, "changed", count);
    }

    public void report(Progress entry) {
        var dim = entry.selection()
            .dimension();
        boolean terminal = entry.state() == State.COMPLETE || entry.state() == State.CANCELLED;
        if (!silent || entry.state() != State.RUNNING) {
            Chunker.LOG.info(
                "Dimension {} {} index {}/{} chunks {} elapsed {} ms last {}",
                dim,
                entry.state(),
                entry.next(),
                entry.total(),
                entry.completed(),
                entry.elapsedMillis(),
                entry.last());
            String owner = owners.get(dim);
            if (owner != null) {
                var player = runtime.server()
                    .getConfigurationManager()
                    .func_152612_a(owner);
                if (player != null) progress(player, entry);
            }
        }
        if (terminal) owners.remove(dim);
    }

    private static void progress(ICommandSender sender, Progress entry) {
        double percentage = entry.total() == 0 ? 0 : 100d * entry.next() / entry.total();
        var state = new ChatComponentTranslation(
            "chunker.state." + entry.state()
                .name()
                .toLowerCase(Locale.ROOT));
        message(
            sender,
            "progress",
            entry.selection()
                .dimension(),
            state,
            decimal(percentage),
            entry.next(),
            entry.total(),
            entry.completed(),
            decimal(entry.rate()),
            entry.etaSeconds() < 0 ? "?" : entry.etaSeconds());
    }

    private void status(ICommandSender sender) {
        var stats = runtime.statistics();
        var settings = runtime.settings();
        message(
            sender,
            "status",
            settings.mode()
                .name()
                .toLowerCase(Locale.ROOT),
            settings.radius(),
            decimal(runtime.mspt()),
            stats.players(),
            stats.previews(),
            stats.generated(),
            stats.stored(),
            stats.sent(),
            stats.acknowledged(),
            stats.pending(),
            stats.errors());
    }

    private static String decimal(double number) {
        return String.format(Locale.ROOT, "%.2f", number);
    }

    private static void describe(ICommandSender sender, Selection area) {
        message(
            sender,
            "selection",
            area.dimension(),
            area.shape(),
            area.centerX(),
            area.centerZ(),
            area.radiusX(),
            area.radiusZ(),
            area.pattern(),
            area.limit());
    }

    private static void message(ICommandSender sender, String key, Object... args) {
        var text = new ChatComponentTranslation("chunker." + key, args);
        sender.addChatMessage(translateOnServer(sender) ? new ChatComponentText(text.getUnformattedText()) : text);
    }

    private static boolean translateOnServer(ICommandSender sender) {
        return sender instanceof EntityPlayerMP player && !TerrainNetwork.hasClient(player);
    }

    private static CommandException localizedError(ICommandSender sender, CommandException error) {
        if (!error.getMessage()
            .startsWith("chunker.") || !translateOnServer(sender)) return error;
        var text = new ChatComponentTranslation(error.getMessage(), error.getErrorOjbects()).getUnformattedText();
        return error instanceof WrongUsageException ? new WrongUsageException("%s", text)
            : new CommandException("%s", text);
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args.length == 0) return List.of();
        String key = args[0].toLowerCase(Locale.ROOT);
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.addAll(Selections.EDITS);
            options.addAll(ACTIONS);
        } else if (key.equals("map")) {
            if (args.length == 2) options.addAll(MAP_ACTIONS);
            else if (args.length == 3) {
                var policy = runtime.settings()
                    .map();
                if ("operatorsOnly".equalsIgnoreCase(args[1])) options.addAll(List.of("on", "off"));
                else if ("sendPerTick".equalsIgnoreCase(args[1])) options.add(Integer.toString(policy.sendPerTick()));
                else if ("bytesPerTick".equalsIgnoreCase(args[1])) options.add(Integer.toString(policy.bytesPerTick()));
                else if ("refreshSeconds".equalsIgnoreCase(args[1]))
                    options.add(Integer.toString(policy.refreshSeconds()));
                else if ("refreshPerTick".equalsIgnoreCase(args[1]))
                    options.add(Integer.toString(policy.refreshPerTick()));
            }
        } else if (key.equals("tps") || key.equals("performance")) {
            for (var option : PERFORMANCE) {
                if (args.length == 2) options.add(option.key());
                else if (args.length == 3 && option.key()
                    .equalsIgnoreCase(args[1])) {
                        if (option.toggle()) options.addAll(List.of("true", "false", "on", "off"));
                        else {
                            if ("workMillis".equals(option.key())) options.add("auto");
                            options.add(
                                option.read()
                                    .apply(
                                        runtime.settings()
                                            .performance())
                                    .toString());
                        }
                    }
            }
        } else if (args.length == 2 && TARGETED.contains(key)) {
            for (int id : DimensionManager.getIDs()) options.add(Integer.toString(id));
            if (!"world".equals(key)) options.add("*");
        } else if (key.equals("shape") && args.length == 2 || key.equals("start") && args.length == 3) {
            options.addAll(Shape.names());
        } else if (key.equals("pattern") && args.length == 2) options.addAll(Traversal.PATTERNS);
        else if (key.equals("auto") && args.length == 2) options.addAll(List.of("preview", "real", "off", "radius"));
        return getListOfStringsFromIterableMatchingLastWord(args, options);
    }
}
