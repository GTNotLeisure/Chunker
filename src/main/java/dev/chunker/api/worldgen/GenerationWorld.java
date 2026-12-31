package dev.chunker.api.worldgen;

public record GenerationWorld(long seed, int dimension, String worldType, String generator, boolean hasSky) {}
