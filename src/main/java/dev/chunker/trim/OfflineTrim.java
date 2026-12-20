package dev.chunker.trim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import dev.chunker.area.Selection;
import dev.chunker.area.Selection.Footprint;
import dev.chunker.storage.Regions;
import dev.chunker.storage.WorldLock;

public class OfflineTrim {

    private static final List<String> HELP_KEYS = List.of(
        "help.title",
        "help.usage",
        "help.options",
        "help.compact",
        "help.stop",
        "help.world",
        "help.radii",
        "help.mode",
        "help.backup");
    private static final Map<String, String> MESSAGES = loadMessages();

    public record Options(Path world, String folder, Footprint area, boolean inside, long cutoff, long inhabited,
        boolean apply, boolean compact) {

        public Options(Path world, String folder, Footprint area, boolean inside, long cutoff, long inhabited,
            boolean apply) {
            this(world, folder, area, inside, cutoff, inhabited, apply, false);
        }
    }

    private OfflineTrim() {}

    public static void main(String[] args) {
        var list = Arrays.asList(args);
        if (args.length == 0 || list.contains("--help") || list.contains("-h")) {
            printHelp();
            return;
        }
        try {
            var options = parse(args);
            if (options.apply()) {
                try (var lock = new WorldLock(options.world())) {
                    execute(options);
                }
            } else execute(options);
        } catch (IOException | RuntimeException error) {
            System.err.println(text("aborted", error.getMessage()));
            if (error instanceof IllegalArgumentException) System.err.println(text("help.hint"));
            System.exit(1);
        }
    }

    private static void printHelp() {
        for (var key : HELP_KEYS) System.out.println(text(key));
    }

    private static Map<String, String> loadMessages() {
        var entries = new HashMap<String, String>();
        readLanguage(entries, "en_US");
        var locale = Locale.getDefault();
        String language = locale.getLanguage();
        String country = locale.getCountry();
        boolean matched = !country.isEmpty() && readLanguage(entries, language + "_" + country);
        if (!matched && "zh".equals(language)) readLanguage(entries, "zh_CN");
        return Map.copyOf(entries);
    }

    private static boolean readLanguage(Map<String, String> target, String code) {
        String resource = "/assets/chunker/lang/" + code + ".lang";
        try (var stream = OfflineTrim.class.getResourceAsStream(resource)) {
            if (stream == null) return false;
            try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    int split = line.indexOf('=');
                    if (split > 0) target.put(line.substring(0, split), line.substring(split + 1));
                }
            }
            return true;
        } catch (IOException ignored) {
            // Fall back to English or raw message keys if a bundled language file cannot be read.
            return false;
        }
    }

    private static String text(String key, Object... args) {
        String full = "chunker.trim." + key;
        String template = MESSAGES.getOrDefault(full, full);
        return args.length == 0 ? template : String.format(Locale.ROOT, template, args);
    }

    private static Options parse(String[] args) throws IOException {
        var world = Path.of(args[0])
            .toRealPath();
        // Crucible also places a level.dat inside dimension folders, but the server only locks the Overworld root
        // directory.
        var parent = world.getParent();
        if (parent != null && world.getFileName()
            .toString()
            .matches("(?i)DIM-?[0-9]+") && Files.isRegularFile(parent.resolve("level.dat"))) {
            throw new IOException("Use the Overworld save root with --dimension <id>: " + parent);
        }
        if (!Files.isRegularFile(world.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(world.resolve("chunker"))
            || Files.isSymbolicLink(world.resolve("chunker/backups")))
            throw new IOException("Expected a world directory containing level.dat");
        String shape = "square", folder = "";
        double x = Double.NaN, z = Double.NaN, rx = Double.NaN, rz = Double.NaN;
        boolean inside = false, apply = false, compact = false;
        long cutoff = -1, inhabited = -1;
        var seen = new HashSet<String>();
        for (int i = 1; i < args.length; i++) {
            if (!seen.add(args[i])) throw new IllegalArgumentException("Duplicate option: " + args[i]);
            int required = switch (args[i]) {
                case "--center" -> 2;
                case "--apply", "--inside", "--compact" -> 0;
                default -> 1;
            };
            if (i + required >= args.length) throw new IllegalArgumentException("Missing value for option: " + args[i]);
            switch (args[i]) {
                case "--center" -> {
                    x = Double.parseDouble(args[++i]);
                    z = Double.parseDouble(args[++i]);
                }
                case "--radius" -> {
                    rx = Double.parseDouble(args[++i]);
                    rz = i + 1 < args.length && !args[i + 1].startsWith("--") ? Double.parseDouble(args[++i]) : rx;
                }
                case "--shape" -> shape = args[++i];
                case "--dimension" -> {
                    int dim = Integer.parseInt(args[++i]);
                    folder = dim == 0 ? "" : "DIM" + dim;
                }
                case "--inside" -> inside = true;
                case "--apply" -> apply = true;
                case "--compact" -> compact = true;
                case "--inhabited" -> {
                    inhabited = Long.parseLong(args[++i]);
                    if (inhabited < 0) throw new IllegalArgumentException("Invalid value for --inhabited");
                }
                case "--older-than-days" -> {
                    long days = Long.parseLong(args[++i]);
                    cutoff = Instant.now()
                        .getEpochSecond() - Math.multiplyExact(days, 86400);
                    if (days < 0 || cutoff < 0)
                        throw new IllegalArgumentException("Invalid value for --older-than-days");
                }
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        if (Files.isSymbolicLink(world.resolve(folder)))
            throw new IOException("Dimension directory cannot be a symbolic link");
        if (compact) {
            if (!List.of("--compact", "--dimension", "--apply")
                .containsAll(seen)) throw new IllegalArgumentException(text("compact.options"));
            return new Options(world, folder, null, false, -1, -1, apply, true);
        }
        var selection = new Selection(0, shape, x, z, rx, rz, "ring", 0).withRadii(rx, rz);
        var footprint = selection.footprint();
        if (rx != rz && !footprint.shape()
            .usesBothRadii()) throw new IllegalArgumentException("Shape accepts one radius: " + shape);
        return new Options(world, folder, footprint, inside, cutoff, inhabited, apply);
    }

    private static void warnAboutCheckpoint(Options options) {
        String folder = options.folder();
        String dimension = folder.isEmpty() ? "0" : folder.substring("DIM".length());
        var checkpoint = options.world()
            .resolve("chunker/tasks")
            .resolve(dimension + ".properties");
        if (Files.exists(checkpoint, LinkOption.NOFOLLOW_LINKS)) {
            System.err.println(text("warning", dimension));
        }
    }

    private static void execute(Options options) throws IOException {
        Path directory = options.world()
            .resolve(options.folder())
            .resolve("region");
        System.out.println(directory);
        if (options.compact()) {
            compact(options, directory);
            return;
        }
        warnAboutCheckpoint(options);
        var area = options.area();
        System.out.println(
            text("summary", text(options.inside() ? "inside" : "outside"), area.x(), area.z(), area.rx(), area.rz()));
        List<RegionEdit> edits = new ArrayList<>();
        long chunks = 0;
        for (var file : Regions.list(directory)) {
            var edit = RegionEdit.plan(file, options);
            if (edit.erase()
                .isEmpty()) continue;
            edits.add(edit);
            chunks += edit.erase()
                .cardinality();
            System.out.println(
                text(
                    "region",
                    file.getFileName(),
                    edit.erase()
                        .cardinality()));
        }
        System.out.println(text("total", edits.size(), chunks));
        if (!options.apply() || edits.isEmpty()) {
            System.out.println(text("unchanged"));
            return;
        }
        apply(options, edits);
    }

    private static void compact(Options options, Path directory) throws IOException {
        var edits = new ArrayList<RegionEdit>();
        for (var file : Regions.list(directory)) edits.add(RegionEdit.plan(file, options));
        if (options.apply() && !edits.isEmpty()) {
            apply(options, edits);
            return;
        }
        var savings = pack(edits, null, null);
        System.out.println(
            text(
                "compact.total",
                Arrays.stream(savings)
                    .filter(delta -> delta > 0)
                    .count(),
                Arrays.stream(savings)
                    .sum()));
        System.out.println(text("unchanged"));
    }

    private static long[] pack(List<RegionEdit> edits, Path originals, Path staged) throws IOException {
        var savings = new long[edits.size()];
        if (edits.isEmpty()) return savings;
        // Limit concurrency so each worker holds only a bounded buffer set, and wait for all workers to close their
        // files before committing.
        int workers = Math.min(
            edits.size(),
            Math.min(
                4,
                Runtime.getRuntime()
                    .availableProcessors()));
        var next = new AtomicInteger();
        Callable<Void> worker = () -> {
            try (var packer = new RegionPacker()) {
                for (int i = next.getAndIncrement(); i < edits.size(); i = next.getAndIncrement()) {
                    var edit = edits.get(i);
                    if (staged == null) savings[i] = edit.length() - packer.measure(edit.file());
                    else {
                        var name = edit.file()
                            .getFileName();
                        var copy = originals.resolve(name);
                        var target = staged.resolve(name);
                        Files.copy(edit.file(), copy, StandardCopyOption.COPY_ATTRIBUTES);
                        edit.verify(copy);
                        savings[i] = edit.length() - packer.write(copy, target);
                        if (savings[i] == 0) {
                            Files.delete(target);
                            Files.delete(copy);
                        }
                    }
                    if (savings[i] < 0) throw new IOException("Packed region grew " + edit.file());
                }
            } catch (IOException | RuntimeException error) {
                next.set(edits.size());
                throw error;
            }
            return null;
        };
        try (var pool = Executors.newFixedThreadPool(workers)) {
            for (var task : pool.invokeAll(Collections.nCopies(workers, worker))) task.get();
        } catch (ExecutionException error) {
            if (error.getCause() instanceof IOException failure) throw failure;
            throw new IOException("Region compaction failed", error.getCause());
        } catch (InterruptedException stopped) {
            Thread.currentThread()
                .interrupt();
            throw new IOException("Region compaction interrupted", stopped);
        }
        return savings;
    }

    private static void apply(Options options, List<RegionEdit> edits) throws IOException {
        for (var edit : edits) {
            if (!Files.isWritable(edit.file())) throw new IOException("Read-only region: " + edit.file());
        }
        var backups = Files.createDirectories(
            options.world()
                .resolve("chunker/backups"));
        var run = Files.createTempDirectory(
            backups,
            (options.compact() ? "compact-" : "trim-") + Instant.now()
                .getEpochSecond() + "-");
        var originals = run.resolve(options.folder())
            .resolve("region");
        var staged = run.resolve("pending");
        var changes = new ArrayList<RegionEdit>();
        long saved = 0;
        try {
            Files.createDirectories(originals);
            Files.createDirectory(staged);
            if (options.compact()) {
                var savings = pack(edits, originals, staged);
                for (int i = 0; i < edits.size(); i++) {
                    if (savings[i] > 0) changes.add(edits.get(i));
                    saved += savings[i];
                }
            } else {
                for (var edit : edits) {
                    var name = edit.file()
                        .getFileName();
                    var copy = originals.resolve(name);
                    Files.copy(edit.file(), copy, StandardCopyOption.COPY_ATTRIBUTES);
                    edit.verify(copy);
                    edit.rewrite(copy, staged.resolve(name));
                    changes.add(edit);
                }
            }
        } catch (IOException | RuntimeException error) {
            // Original region files are not modified until the commit loop, so clean up only the temporary files
            // created by this staging run.
            try {
                discard(run, originals, staged, edits, false);
            } catch (IOException cleanup) {
                error.addSuppressed(cleanup);
                System.err.println(text("pending", run));
            }
            throw error;
        }
        if (changes.isEmpty()) {
            discard(run, originals, staged, edits, false);
            System.out.println(text("unchanged"));
            return;
        }
        System.out.println(text("backup", originals));
        var committed = new ArrayList<RegionEdit>();
        try {
            for (var edit : changes) {
                Path name = edit.file()
                    .getFileName();
                edit.verify(originals.resolve(name));
                replace(staged.resolve(name), edit.file());
                committed.add(edit);
            }
        } catch (IOException | RuntimeException problem) {
            for (var edit : committed) {
                var name = edit.file()
                    .getFileName();
                try {
                    Files.copy(
                        originals.resolve(name),
                        staged.resolve(name),
                        StandardCopyOption.COPY_ATTRIBUTES,
                        StandardCopyOption.REPLACE_EXISTING);
                    replace(staged.resolve(name), edit.file());
                } catch (IOException | RuntimeException rollback) {
                    problem.addSuppressed(rollback);
                    System.err.println(text("restore", name));
                }
            }
            // Keep all backup copies after a commit attempt, even if rolling back partially failed.
            try {
                discard(run, originals, staged, changes, true);
            } catch (IOException cleanup) {
                problem.addSuppressed(cleanup);
                System.err.println(text("pending", run));
            }
            throw problem;
        }
        Files.delete(staged);
        if (options.compact()) System.out.println(text("compact.total", changes.size(), saved));
        else System.out.println(text("complete"));
    }

    private static void discard(Path run, Path originals, Path staged, List<RegionEdit> edits, boolean keepBackups)
        throws IOException {
        IOException failure = null;
        for (var edit : edits) {
            var name = edit.file()
                .getFileName();
            failure = remove(staged.resolve(name), failure);
            if (!keepBackups) failure = remove(originals.resolve(name), failure);
        }
        failure = remove(staged, failure);
        if (!keepBackups) {
            failure = remove(originals, failure);
            if (!run.equals(originals.getParent())) failure = remove(originals.getParent(), failure);
            failure = remove(run, failure);
        }
        if (failure != null) throw failure;
    }

    private static IOException remove(Path path, IOException failure) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            if (failure == null) return error;
            failure.addSuppressed(error);
        }
        return failure;
    }

    private static void replace(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
