package dev.chunker.integration;

import java.lang.reflect.Field;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

/** An optional exact Random transition. An inaccessible or replaced generator always stays native. */
public class RandomSeed {

    protected static final long MULTIPLIER = 0x5DEECE66DL;
    protected static final long MASK = (1L << 48) - 1;
    private static final Advance[] DOUBLES = Advance.groups(66, 2);
    private static final Field SEED = seedField();

    protected record Advance(long scale, long offset) {

        protected static Advance[] groups(int limit, int stride) {
            var jumps = new Advance[limit + 1];
            for (int i = 1; i <= limit; i++) jumps[i] = steps((long) stride * i);
            return jumps;
        }

        protected long apply(long state) {
            return (state * scale + offset) & MASK;
        }

        protected static Advance steps(long draws) {
            long scale = 1, offset = 0;
            long factor = MULTIPLIER, add = 11;
            for (; draws != 0; draws >>>= 1) {
                if ((draws & 1) != 0) {
                    scale *= factor;
                    offset = offset * factor + add;
                }
                add *= factor + 1;
                factor *= factor;
            }
            return new Advance(scale & MASK, offset & MASK);
        }
    }

    private RandomSeed() {}

    private static Field seedField() {
        try {
            var field = Random.class.getDeclaredField("seed");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    protected static AtomicLong state(Random random) {
        return random != null && random.getClass() == Random.class ? seedOf(random) : null;
    }

    private static AtomicLong seedOf(Random random) {
        if (SEED == null) return null;
        try {
            return SEED.get(random) instanceof AtomicLong state ? state : null;
        } catch (IllegalAccessException unavailable) {
            return null;
        }
    }

    // BOP delegates nextInt to its parent, but inherits nextDouble and next from Random.
    // Even when a volume is empty, consume the radius draws on the wrapper itself.
    public static boolean standardDoubles(Random random) {
        var type = random.getClass();
        return type == Random.class || type.getSuperclass() == Random.class && type.getName()
            .equals("biomesoplenty.common.utils.RandomForcedPositiveOwned");
    }

    // BOP routes integer draws to the parent, but the wrapper has its own float and double stream.
    public static long readDoubles(Random random) {
        var seed = standardDoubles(random) ? seedOf(random) : null;
        return seed == null ? -1L : seed.get();
    }

    /** Advance a verified callback-free sequence. Each double consumes two transitions on the wrapper itself. */
    public static void skipDoubles(Random random, int count) {
        if (count <= 0) return;
        var seed = standardDoubles(random) ? seedOf(random) : null;
        if (seed != null) {
            var jump = count < DOUBLES.length ? DOUBLES[count] : Advance.steps(2L * count);
            long before = seed.get();
            if (seed.compareAndSet(before, jump.apply(before))) return;
        }
        for (int i = 0; i < count; i++) random.nextDouble();
    }

    public static long read(Random random) {
        var seed = state(random);
        return seed == null ? -1L : seed.get();
    }

    public static boolean commit(Random random, long before, long after) {
        var seed = state(random);
        return seed != null && before >= 0 && after >= 0 && seed.compareAndSet(before, after);
    }
}
