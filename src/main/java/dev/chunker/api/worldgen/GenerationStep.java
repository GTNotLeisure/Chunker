package dev.chunker.api.worldgen;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

import dev.chunker.worldgen.GenerationRuntime;

/**
 * Register once during mod initialization. A planner must be pure, reentrant and return a non-null,
 * deeply immutable value. It can run speculatively, including for coordinates that are never generated.
 * Original Forge callbacks own all live effects and must handle a missing result.
 */
public class GenerationStep<T> {

    public static final int API_VERSION = 1;
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public record Input<T> (GenerationStep<T> step, int radius) {

        public Input {
            Objects.requireNonNull(step);
            if (step.requiresSnapshot()) throw new IllegalArgumentException("Snapshot results are one-shot");
            if (radius < 0) throw new IllegalArgumentException("Negative dependency radius");
        }
    }

    private final String id;
    private final ChunkStatus status;
    private final ChunkPyramid pyramid;
    private final boolean providerOnly;
    private final LongAdder prepared = new LongAdder();
    private final LongAdder claimed = new LongAdder();
    private final Predicate<GenerationWorld> enabled;
    private final List<Input<?>> inputs;
    private final Function<WorldGenRegion, T> planner;

    private GenerationStep(String id, ChunkStatus status, ChunkPyramid pyramid, boolean providerOnly,
        Predicate<GenerationWorld> enabled, List<Input<?>> inputs, Function<WorldGenRegion, T> planner) {
        if (!ID.matcher(id)
            .matches()) throw new IllegalArgumentException("Expected namespace:path for " + id);
        this.id = id;
        this.status = Objects.requireNonNull(status);
        this.pyramid = pyramid;
        this.providerOnly = providerOnly;
        this.enabled = Objects.requireNonNull(enabled);
        this.planner = planner;
        this.inputs = List.copyOf(inputs);
        var unique = new HashSet<GenerationStep<?>>();
        for (var input : this.inputs) {
            var source = input.step();
            if (source.pyramid != pyramid || !unique.add(source)
                || input.radius() > pyramid.radius(status, source.status()))
                throw new IllegalArgumentException("Invalid dependency " + source.id() + " for " + id);
        }
    }

    public static <T> GenerationStep<T> register(String id, ChunkStatus status, Predicate<GenerationWorld> enabled,
        List<Input<?>> inputs, Function<WorldGenRegion, T> planner) {
        return register(id, status, ChunkPyramid.GENERATION, false, enabled, inputs, planner);
    }

    /**
     * Root claims are needed only when providing new terrain. An explicit downstream dependency
     * can still request this step at any valid position, including already loaded terrain.
     */
    public static <T> GenerationStep<T> registerProvider(String id, ChunkStatus status,
        Predicate<GenerationWorld> enabled, List<Input<?>> inputs, Function<WorldGenRegion, T> planner) {
        return register(id, status, ChunkPyramid.GENERATION, true, enabled, inputs, planner);
    }

    /**
     * A read-only step for active Anvil restores. A shared input for a neighboring coordinate
     * can run without that coordinate being loaded. Its planner must not depend on live data.
     */
    public static <T> GenerationStep<T> registerLoading(String id, ChunkStatus status,
        Predicate<GenerationWorld> enabled, List<Input<?>> inputs, Function<WorldGenRegion, T> planner) {
        return register(id, status, ChunkPyramid.LOADING, false, enabled, inputs, planner);
    }

    private static <T> GenerationStep<T> register(String id, ChunkStatus status, ChunkPyramid pyramid,
        boolean providerOnly, Predicate<GenerationWorld> enabled, List<Input<?>> inputs,
        Function<WorldGenRegion, T> planner) {
        var step = new GenerationStep<>(
            id,
            status,
            pyramid,
            providerOnly,
            enabled,
            inputs,
            Objects.requireNonNull(planner));
        GenerationRuntime.register(step);
        return step;
    }

    /**
     * A root with an explicit, detached input supplied by a server callback. Unlike a speculative
     * step, it survives a change of lookahead until claimed, replaced, evicted or invalidated.
     * Its declared inputs are regular earlier steps and obey the same region rules.
     */
    public static class Snapshot<I, T> {

        public static final int MAX_PENDING = 128;
        private final GenerationStep<T> step;
        private final BiFunction<WorldGenRegion, I, T> planner;

        private Snapshot(GenerationStep<T> step, BiFunction<WorldGenRegion, I, T> planner) {
            this.step = step;
            this.planner = Objects.requireNonNull(planner);
        }

        public String id() {
            return step.id();
        }

        public ChunkStatus status() {
            return step.status();
        }

        public ChunkPyramid pyramid() {
            return step.pyramid();
        }

        public long preparedCount() {
            return step.preparedCount();
        }

        public long claimedCount() {
            return step.claimedCount();
        }

        /** Submit immutable data. A new submission supersedes the old one at these coordinates. */
        public boolean submit(World world, int chunkX, int chunkZ, I input) {
            Objects.requireNonNull(input);
            return GenerationRuntime.submit(step, world, chunkX, chunkZ, task(input));
        }

        /**
         * Bind once at mod initialization. Generation captures run at the server's ChunkEvent.Load,
         * including restored terrain. Loading captures run before Anvil entity restoration.
         * Copy only immutable inputs, return null to decline, and never modify or retain the chunk.
         */
        public Snapshot<I, T> captureOnLoad(Function<Chunk, I> capture) {
            Objects.requireNonNull(capture);
            GenerationRuntime.capture(step, chunk -> {
                var input = capture.apply(chunk);
                return input == null ? null : task(input);
            });
            return this;
        }

        /**
         * Bind a generation FEATURES snapshot just before the provider starts population. Only copy detached
         * inputs here. A null skips this pass. Claim with take(center) in the original callback and revalidate
         * live content. Accessed neighbors must still have the same publication or absence when claimed.
         */
        public Snapshot<I, T> captureOnPopulate(Function<PopulationRegion, I> capture) {
            Objects.requireNonNull(capture);
            GenerationRuntime.capturePopulation(step, region -> {
                var input = capture.apply(region);
                return input == null ? null : task(input);
            });
            return this;
        }

        private Function<WorldGenRegion, T> task(I input) {
            return region -> {
                var result = Objects.requireNonNull(planner.apply(region, input), step.id);
                step.prepared.increment();
                return result;
            };
        }

        /** Consume an automatic capture only for its original, currently published chunk. */
        public Optional<T> take(Chunk chunk) {
            var value = GenerationRuntime.take(step, chunk);
            if (value.isPresent()) step.claimed.increment();
            return value;
        }

        /** Claim an automatic capture from a generator callback without providing or loading a chunk. */
        public Optional<T> takePublished(World world, IChunkProvider generator, int chunkX, int chunkZ) {
            var value = GenerationRuntime.takePublished(step, world, generator, chunkX, chunkZ);
            if (value.isPresent()) step.claimed.increment();
            return value;
        }

        /** Consume once, even on a miss. Check all live assumptions before using a result. */
        public Optional<T> take(World world, int chunkX, int chunkZ) {
            return step.take(world, chunkX, chunkZ);
        }

        public Optional<T> take(World world, IChunkProvider generator, int chunkX, int chunkZ) {
            return step.take(world, generator, chunkX, chunkZ);
        }

        public void cancel(World world, int chunkX, int chunkZ) {
            GenerationRuntime.cancel(step, world, chunkX, chunkZ);
        }
    }

    /** Register during mod initialization. No calls are scheduled until submit succeeds. */
    public static <I, T> Snapshot<I, T> registerSnapshot(String id, ChunkStatus status,
        Predicate<GenerationWorld> enabled, List<Input<?>> inputs, BiFunction<WorldGenRegion, I, T> planner) {
        return snapshot(id, status, ChunkPyramid.GENERATION, enabled, inputs, planner);
    }

    /** Submit private data during a restore and claim it during a later generation callback. */
    public static <I, T> Snapshot<I, T> registerLoadingSnapshot(String id, ChunkStatus status,
        Predicate<GenerationWorld> enabled, List<Input<?>> inputs, BiFunction<WorldGenRegion, I, T> planner) {
        return snapshot(id, status, ChunkPyramid.LOADING, enabled, inputs, planner);
    }

    private static <I, T> Snapshot<I, T> snapshot(String id, ChunkStatus status, ChunkPyramid pyramid,
        Predicate<GenerationWorld> enabled, List<Input<?>> inputs, BiFunction<WorldGenRegion, I, T> planner) {
        var step = new GenerationStep<T>(id, status, pyramid, false, enabled, inputs, null);
        var snapshot = new Snapshot<>(step, planner);
        GenerationRuntime.register(step);
        return snapshot;
    }

    public boolean requiresSnapshot() {
        return planner == null;
    }

    /** Query the installed runtime without inlining the compile-time constant. */
    public static int apiVersion() {
        return API_VERSION;
    }

    /**
     * Call on the server after changing generator settings. Discard all dependent results,
     * including those held by other mods. Running planners can finish on their private inputs.
     */
    public static void invalidateAll() {
        GenerationRuntime.invalidateAll();
    }

    public String id() {
        return id;
    }

    public ChunkStatus status() {
        return status;
    }

    public ChunkPyramid pyramid() {
        return pyramid;
    }

    public boolean providerOnly() {
        return providerOnly;
    }

    /** Successful computations, including speculative work and shared dependencies, across worlds. */
    public long preparedCount() {
        return prepared.sum();
    }

    /** Successful claims at live call sites. Reading a dependency does not consume a claim. */
    public long claimedCount() {
        return claimed.sum();
    }

    public Input<T> within(int radius) {
        return new Input<>(this, radius);
    }

    public List<Input<?>> inputs() {
        return inputs;
    }

    public boolean enabled(GenerationWorld world) {
        return enabled.test(world);
    }

    public T prepare(WorldGenRegion region) {
        if (requiresSnapshot()) throw new IllegalStateException("Missing input for " + id);
        var value = Objects.requireNonNull(planner.apply(region), id);
        prepared.increment();
        return value;
    }

    /** Consume once at the original call site. Never waits, loads a neighbor or advances a random stream. */
    public Optional<T> take(World world, int chunkX, int chunkZ) {
        return claim(world, null, chunkX, chunkZ);
    }

    public Optional<T> take(World world, IChunkProvider generator, int chunkX, int chunkZ) {
        if (generator == null) return Optional.empty();
        return claim(world, generator, chunkX, chunkZ);
    }

    private Optional<T> claim(World world, IChunkProvider generator, int x, int z) {
        var value = GenerationRuntime.take(this, world, generator, x, z);
        if (value.isPresent()) claimed.increment();
        return value;
    }
}
