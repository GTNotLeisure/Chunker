package dev.chunker.integration;

import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

import dev.chunker.integration.RandomSeed.Advance;

/**
 * Plant generators roll six consecutive power-of-two offsets before consulting the world. Reserve exactly those six
 * draws in the original Random, so block callbacks still see the correct state and can advance it themselves.
 */
public class PlantOffsets {

    private static final PlantOffsets DISABLED = new PlantOffsets(null);
    private static final Advance[] GROUPS = Advance.groups(256, 6);
    private static final Advance FIRST = Advance.steps(1);
    private static final Advance SECOND = Advance.steps(2);
    private static final Advance THIRD = Advance.steps(3);
    private static final Advance FOURTH = Advance.steps(4);
    private static final Advance FIFTH = Advance.steps(5);
    private static final Advance SIXTH = GROUPS[1];

    private final AtomicLong seed;
    private int remaining;

    private PlantOffsets(AtomicLong seed) {
        this.seed = seed;
    }

    public interface Wrapped {

        Random chunker$parent();
    }

    @FunctionalInterface
    public interface Rejection<T> {

        boolean rejects(T context, int x, int y, int z);
    }

    public static int observe(int pattern, int bound) {
        if (pattern < 0 || pattern >= 0x100000 || (bound != 2 && bound != 4 && bound != 8)) return -1;
        return pattern << 4 | bound;
    }

    public static PlantOffsets afterTrial(Random random, int pattern, boolean generating) {
        // BOP water reeds have a two-block vertical range. The other generators use four.
        return generating && (pattern == 0x884488 || pattern == 0x882288) ? bind(random) : DISABLED;
    }

    public static PlantOffsets bind(Random random) {
        var state = stateOf(random);
        return state == null ? DISABLED : new PlantOffsets(state);
    }

    private static AtomicLong stateOf(Random random) {
        if (random instanceof Wrapped wrapped && random.getClass()
            .getSuperclass() == Random.class) random = wrapped.chunker$parent();
        return RandomSeed.state(random);
    }

    // A proven empty scatter has no placements, callbacks or variable-bound draws. Compose the
    // Random transition by repeated squaring and reserve the entire sequence with a single CAS.
    public static boolean advanceEmpty(Random random, int attempts) {
        if (attempts <= 0) return false;
        var seed = stateOf(random);
        if (seed == null) return false;
        var jump = attempts < GROUPS.length ? GROUPS[attempts] : Advance.steps(6L * attempts);
        long initial = seed.get();
        return seed.compareAndSet(initial, jump.apply(initial));
    }

    // Peek only across callback-free misses. The first uncertain candidate must still draw
    // its coordinates in the generator, where placement may consume more random values.
    public static <T> int skipRejected(Random random, int attempts, int x, int y, int z, T context,
        Rejection<T> rejection) {
        return skipRejected(random, attempts, x, y, z, context, rejection, 62);
    }

    public static <T> int skipReeds(Random random, int attempts, int x, int y, int z, T context,
        Rejection<T> rejection) {
        return skipRejected(random, attempts, x, y, z, context, rejection, 63);
    }

    // Keep the 48-bit seed in the high bits. Long overflow then performs the modulo
    // reduction, and each power-of-two draw needs only an unsigned shift.
    private static long advance(long state, Advance jump) {
        return state * jump.scale() + (jump.offset() << 16);
    }

    private static <T> int skipRejected(Random random, int attempts, int x, int y, int z, T context,
        Rejection<T> rejection, int verticalShift) {
        var seed = stateOf(random);
        if (seed == null) return 0;
        long initial = seed.get(), state = initial << 16;
        int skipped = 0;
        while (skipped < attempts) {
            long next = advance(state, SIXTH);
            int dx = (int) (advance(state, FIRST) >>> 61) - (int) (advance(state, SECOND) >>> 61);
            int dy = (int) (advance(state, THIRD) >>> verticalShift) - (int) (advance(state, FOURTH) >>> verticalShift);
            int dz = (int) (advance(state, FIFTH) >>> 61) - (int) (next >>> 61);
            if (!rejection.rejects(context, x + dx, y + dy, z + dz)) break;
            state = next;
            skipped++;
        }
        return skipped != 0 && seed.compareAndSet(initial, state >>> 16) ? skipped : 0;
    }

    public int next(Random random, int bound) {
        if (seed == null || remaining < 0) return random.nextInt(bound);
        if (remaining <= 1) {
            long initial = seed.get();
            long state = initial << 16;
            long next = advance(state, SIXTH);
            if (!seed.compareAndSet(initial, next >>> 16)) {
                // Do not begin another six-draw group in the middle of this one.
                remaining = -1;
                return random.nextInt(bound);
            }
            // Independent affine transitions avoid a chain of six dependent multiplications.
            // The sentinel keeps leading zeroes in the last few packed draws.
            remaining = 1 << 18 | (int) (next >>> 61) << 15
                | (int) (advance(state, FIFTH) >>> 61) << 12
                | (int) (advance(state, FOURTH) >>> 61) << 9
                | (int) (advance(state, THIRD) >>> 61) << 6
                | (int) (advance(state, SECOND) >>> 61) << 3
                | (int) (advance(state, FIRST) >>> 61);
        }
        int bits = remaining & 7;
        remaining >>>= 3;
        return bits * bound >>> 3;
    }
}
