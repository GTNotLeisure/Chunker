package dev.chunker.api.worldgen;

/** Immutable world identity inputs captured on the server. No live provider or world is passed to a planner. */
public record GenerationWorld(long seed, int dimension, String worldType, String generator, boolean hasSky) {}
