package dev.chunker.mixins.late;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import dev.chunker.server.ChunkAccess;

@Pseudo
@Mixin(targets = "astrotibs.villagenames.config.village.VillageGeneratorConfigHandler", remap = false)
public abstract class VillageBiomeMixin {

    @Unique
    private static volatile Map.Entry<String[], Map<String, ArrayList<String>>> chunker$rules;

    // Village starts and individual building classes also parse this configuration directly.
    @WrapMethod(method = "unpackBiomes", require = 0)
    private static Map<String, ArrayList<String>> chunker$biomes(String[] rules,
        Operation<Map<String, ArrayList<String>>> unpack) {
        if (!ChunkAccess.generating() || rules == null) return unpack.call((Object) rules);
        var cached = chunker$rules;
        if (cached == null || !Arrays.equals(cached.getKey(), rules)) {
            var snapshot = rules.clone();
            cached = Map.entry(snapshot, unpack.call((Object) snapshot));
            chunker$rules = cached;
        }
        // Preserve the parser's ownership contract. Only immutable strings can escape the snapshot.
        var result = new HashMap<String, ArrayList<String>>();
        for (var entry : cached.getValue()
            .entrySet()) result.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        return result;
    }
}
