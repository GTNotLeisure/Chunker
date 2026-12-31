package dev.chunker.api.worldgen;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiFunction;
import java.util.function.Function;

import net.minecraft.world.World;

import dev.chunker.worldgen.GenerationRuntime;

/**
 * Register once during mod initialization. Each worker owns its cursor. Inputs and results must be immutable and
 * independent of live state.
 */
public class GenerationSeries<I, T> {

    @FunctionalInterface
    public interface Cursor<T> {

        T next();

        /** Advance private state without building a value the server already missed. */
        default void skip() {
            next();
        }
    }

    public static final int MAX_LENGTH = 256;
    private final String id;
    private final Function<I, Cursor<T>> factory;
    private final boolean indexed;
    private final LongAdder prepared = new LongAdder();
    private final LongAdder claimed = new LongAdder();

    private GenerationSeries(String id, Function<I, Cursor<T>> factory, boolean indexed) {
        if (!id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
            throw new IllegalArgumentException("Expected namespace:path for " + id);
        this.id = id;
        this.indexed = indexed;
        this.factory = Objects.requireNonNull(factory);
    }

    public static <I, T> GenerationSeries<I, T> register(String id, Function<I, Cursor<T>> factory) {
        var series = new GenerationSeries<>(id, factory, false);
        GenerationRuntime.registerSeries(series);
        return series;
    }

    /**
     * Workers may share the snapshot, process zero-based indices out of order and skip late entries. The server
     * consumes positions in order via takeNext.
     */
    public static <I, T> GenerationSeries<I, T> registerIndexed(String id, BiFunction<I, Integer, T> planner) {
        Objects.requireNonNull(planner);
        var series = new GenerationSeries<I, T>(id, snapshot -> new Cursor<T>() {

            private int index;

            @Override
            public T next() {
                return planner.apply(snapshot, index++);
            }

            @Override
            public void skip() {
                index++;
            }
        }, true);
        GenerationRuntime.registerSeries(series);
        return series;
    }

    public boolean indexed() {
        return indexed;
    }

    public String id() {
        return id;
    }

    public Cursor<T> open(I snapshot) {
        var cursor = Objects.requireNonNull(factory.apply(snapshot), id);
        return new Cursor<>() {

            @Override
            public T next() {
                var value = Objects.requireNonNull(cursor.next(), id);
                prepared.increment();
                return value;
            }

            @Override
            public void skip() {
                cursor.skip();
            }
        };
    }

    /** Start on the server. A new submission retires the previous sequence. */
    public boolean start(World world, I snapshot, int length) {
        if (length < 1 || length > MAX_LENGTH) throw new IllegalArgumentException("Invalid series length " + length);
        return GenerationRuntime.start(this, world, Objects.requireNonNull(snapshot), length);
    }

    /**
     * Advance without waiting, even on a miss. Fall back to native generation if the result is absent or no longer
     * matches live inputs.
     */
    public Optional<T> takeNext(World world) {
        var result = GenerationRuntime.next(this, world);
        if (result.isPresent()) claimed.increment();
        return result;
    }

    public void cancel(World world) {
        GenerationRuntime.cancel(this, world);
    }

    public long preparedCount() {
        return prepared.sum();
    }

    public long claimedCount() {
        return claimed.sum();
    }
}
