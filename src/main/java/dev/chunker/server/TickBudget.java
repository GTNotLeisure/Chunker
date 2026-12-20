package dev.chunker.server;

public class TickBudget {

    private static final long MILLIS = 1_000_000L;
    private static final double TARGET = 46.0;
    private double allowance = 28;
    private long started;
    private double average;
    private long deadline;
    private long tickDeadline;
    private int remaining;
    private int scheduled;
    private boolean active;

    public void begin() {
        started = System.nanoTime();
        active = true;
        scheduled = 0;
        remaining = 0;
    }

    public void open(int msptLimit, int workMillis, int maxPerTick) {
        if (!active) {
            remaining = 0;
            return;
        }
        long now = System.nanoTime();
        long elapsed = now - started;
        long headroom = Math.min(msptLimit, 50) * MILLIS - elapsed;
        tickDeadline = now + headroom;
        remaining = average >= msptLimit || headroom <= 0 ? 0 : maxPerTick;
        allowance = Math.min(allowance, workMillis);
        deadline = now + Math.min(headroom, (long) (allowance * MILLIS));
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
        double duration = (System.nanoTime() - started) / 1_000_000.0;
        average += (duration - average) * 0.1;
        // A single population call can overrun the deadline. Grow slowly and shed excess work promptly.
        if (scheduled == 0) return;
        if (average > TARGET || duration > 55) {
            double reduction = Math.max(average - TARGET, (duration - 50) / 4);
            allowance = Math.max(1, allowance - Math.min(4, reduction));
        } else if (average < TARGET - 1) {
            allowance += 0.5;
        }
    }

    public double mspt() {
        return average;
    }
}
