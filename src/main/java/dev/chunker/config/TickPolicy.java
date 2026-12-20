package dev.chunker.config;

public record TickPolicy(boolean tpsProtection, int targetTPS, int minTPS, boolean adaptiveBudget, int msptLimit,
    int workMillis, int chunksPerTick, int reserveMillis, int recoveryMillis) {

    public TickPolicy(int msptLimit, int workMillis, int chunksPerTick) {
        this(true, 20, 18, true, msptLimit, workMillis, chunksPerTick, 4, 2);
    }

    public double tickMillis() {
        return Math.min(1000.0 / targetTPS, msptLimit);
    }
}
