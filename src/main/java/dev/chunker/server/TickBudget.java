package dev.chunker.server;

import dev.chunker.config.TickPolicy;

public class TickBudget {

    private static final long MILLIS = 1_000_000L;
    private static final int TPS_WINDOW = 20;
    private final long[] starts = new long[TPS_WINDOW];
    private int cursor;
    private double tps = 20;
    private double allowance;
    private double budget;
    private double stepMillis;
    private long previousStep;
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
        long now = System.nanoTime();
        double limit = settings.workLimitMillis();
        if (!settings.equals(policy)) {
            allowance = limit;
            stepMillis = 0;
            policy = settings;
        }
        remaining = settings.chunksPerTick();
        previousStep = now;
        if (!settings.tpsProtection()) {
            budget = limit;
            deadline = tickDeadline = now + (long) (budget * MILLIS);
            return;
        }

        double tick = settings.tickMillis();
        double elapsed = (now - started) / (double) MILLIS;
        double target = settings.adaptiveBudget() ? Math.max(1, tick - settings.reserveMillis()) : tick;
        tickDeadline = started + (long) (tick * MILLIS);
        if (settings.adaptiveBudget()) {
            // A step is indivisible. Center its expected overrun around the reserved margin.
            double cost = Math.min(stepMillis * 0.5, target * 0.25);
            budget = Math.min(allowance, Math.min(target - elapsed - cost, tick - elapsed - cost * 2));
        } else budget = Math.min(limit, tick - elapsed);
        if (tps < settings.minTPS() || average >= settings.msptLimit() || budget <= 0) {
            remaining = 0;
            budget = 0;
        }
        deadline = now + (long) (budget * MILLIS);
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
        if (policy.tpsProtection() && policy.adaptiveBudget()) {
            long now = System.nanoTime();
            // The first step can include map work, so prefer subsequent samples within a batch.
            if (scheduled > 1) {
                double sample = Math.min(policy.tickMillis(), (now - previousStep) / (double) MILLIS);
                stepMillis += (sample - stepMillis) * 0.125;
            }
            previousStep = now;
        }
    }

    public void end() {
        if (!active) return;
        active = false;
        double duration = (System.nanoTime() - started) / (double) MILLIS;
        average += (duration - average) * 0.1;
        if (policy == null || !policy.tpsProtection() || !policy.adaptiveBudget()) return;

        double tick = policy.tickMillis();
        double target = Math.max(1, tick - policy.reserveMillis());
        if (scheduled == 0) stepMillis *= 0.875;
        if (scheduled > 0 && (duration > policy.msptLimit() || duration > target && average > target)) {
            double excess = Math.max(average - target, (duration - tick) / 4);
            allowance = Math.max(1, Math.min(allowance, budget) - Math.min(4, excess));
        } else if (duration < target && average < target) {
            double spare = target - Math.max(duration, average);
            allowance = Math.min(policy.workLimitMillis(), allowance + Math.min(policy.recoveryMillis(), spare));
        }
    }

    public double budgetMillis() {
        return budget;
    }

    public double mspt() {
        return average;
    }

    public double tps() {
        return tps;
    }
}
