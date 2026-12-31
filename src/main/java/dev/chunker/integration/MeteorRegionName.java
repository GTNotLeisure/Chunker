package dev.chunker.integration;

import java.util.Locale;

public record MeteorRegionName(int dimension, int x, int z, Locale locale, String name) {

    public boolean matches(int dimension, int x, int z, Locale locale) {
        return this.dimension == dimension && this.x == x && this.z == z && this.locale.equals(locale);
    }
}
