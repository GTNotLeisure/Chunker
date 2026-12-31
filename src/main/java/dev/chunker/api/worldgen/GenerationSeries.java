package dev.chunker.api.worldgen;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiFunction;
import java.util.function.Function;

import net.minecraft.world.World;

import dev.chunker.worldgen.GenerationRuntime;

/**
 * A sequence of detached plans for inputs that first become known inside a live callback.
 * Register once during mod initialization. A stateful cursor is confined to a
 * single worker. Independent indexed results can be prepared concurrently. All inputs and
 * published values must be detached from live state and immutable.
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
     * Register independent positions. The same snapshot may be read by several workers at
     * once. Indices start at zero, may run out of order and may be skipped on a late claim.
     * The server still consumes them in order through takeNext.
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

    /** Open an isolated cursor. Each participating worker owns its cursor. */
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

    /** Submit an immutable snapshot on the server. A new submission retires the previous sequence. */
    public boolean start(World world, I snapshot, int length) {
        if (length < 1 || length > MAX_LENGTH) throw new IllegalArgumentException("Invalid series length " + length);
        return GenerationRuntime.start(this, world, Objects.requireNonNull(snapshot), length);
    }

    /**
     * Consume one position, including on a miss. Never waits. Validate the result against the
     * current live inputs before use. A missing or mismatched result requires the native path.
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
