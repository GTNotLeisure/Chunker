package dev.chunker.server;

import dev.chunker.config.TickPolicy;

public class TickBudget {

    private static final long MILLIS = 1_000_000L;
    private static final int TPS_WINDOW = 20;
    private final long[] starts = new long[TPS_WINDOW];
    private int cursor;
    private double tps = 20;
    private double allowance = 28;
    private long started;
    private double average;
    private long deadline;
    private long tickDeadline;
    private int remaining;
    private int scheduled;
    private boolean active;
    private TickPolicy policy;

    public void begin() {
        started = System.nanoTime();
        // Measure start-to-start intervals so the TPS calculation includes server work outside tick event handlers.
        long previous = starts[cursor];
        starts[cursor] = started;
        cursor = (cursor + 1) % starts.length;
        if (previous != 0 && started > previous)
            tps = Math.min(20, TPS_WINDOW * 1_000_000_000.0 / (started - previous));
        active = true;
        scheduled = 0;
        remaining = 0;
    }

    public void open(int msptLimit, int workMillis, int maxPerTick) {
        open(new TickPolicy(msptLimit, workMillis, maxPerTick));
    }

    public void open(TickPolicy settings) {
        if (!active) return;
        policy = settings;
        long now = System.nanoTime();
        remaining = settings.chunksPerTick();
        if (!settings.tpsProtection()) {
            deadline = tickDeadline = now + settings.workMillis() * MILLIS;
            return;
        }

        long headroom = (long) (settings.tickMillis() * MILLIS) - (now - started);
        if (tps < settings.minTPS() || average >= settings.msptLimit() || headroom <= 0) remaining = 0;
        tickDeadline = now + headroom;
        allowance = Math.min(allowance, settings.workMillis());
        double budget = settings.adaptiveBudget() ? allowance : settings.workMillis();
        deadline = now + Math.min(headroom, (long) (budget * MILLIS));
    }

    public boolean available() {
        return active && remaining > 0 && System.nanoTime() - deadline < 0;
    }

    public boolean canPrefetch() {
        return active && scheduled > 0 && System.nanoTime() - tickDeadline < 0;
    }

    public void used() {
        remaining--;
        scheduled++;
    }

    public void end() {
        if (!active) return;
        active = false;
        double duration = (System.nanoTime() - started) / (double) MILLIS;
        average += (duration - average) * 0.1;
        if (scheduled == 0 || !policy.tpsProtection() || !policy.adaptiveBudget()) return;

        double tick = policy.tickMillis();
        double target = Math.max(1, tick - policy.reserveMillis());
        // Penalize a tick spike only when the current tick also exceeds the limit or target, so a stale average does
        // not keep shrinking the allowance.
        if (duration > policy.msptLimit() || duration > target && average > target) {
            double reduction = Math.max(average - target, (duration - tick) / 4);
            allowance = Math.max(1, allowance - Math.min(4, reduction));
        } else if (duration < target && average < target - 1) {
            double spare = target - Math.max(duration, average);
            allowance = Math.min(policy.workMillis(), allowance + Math.min(policy.recoveryMillis(), spare / 3));
        }
    }

    public double mspt() {
        return average;
    }

    public double tps() {
        return tps;
    }
}
