package dev.chunker.server;

public class TickBudget {

    private long started;
    private double average;
    private long deadline;
    private int remaining;
    private boolean active;

    public void begin() {
        started = System.nanoTime();
        active = true;
    }

    public void open(int msptLimit, int workMillis, int maxPerTick) {
        if (!active) {
            remaining = 0;
            return;
        }
        long now = System.nanoTime();
        long elapsed = now - started;
        long headroom = msptLimit * 1_000_000L - elapsed;
        remaining = average >= msptLimit || headroom <= 0 ? 0 : maxPerTick;
        deadline = now + Math.min(headroom, workMillis * 1_000_000L);
    }

    public boolean available() {
        return remaining > 0 && System.nanoTime() - deadline < 0;
    }

    public void used() {
        remaining--;
    }

    public void end() {
        if (!active) return;
        active = false;
        double duration = (System.nanoTime() - started) / 1_000_000.0;
        average += (duration - average) * 0.1;
    }

    public double mspt() {
        return average;
    }
}
