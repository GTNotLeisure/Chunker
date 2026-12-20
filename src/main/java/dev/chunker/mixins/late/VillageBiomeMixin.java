package dev.chunker.mixins.late;

import java.util.Arrays;
import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import dev.chunker.server.ChunkAccess;

@Pseudo
@Mixin(
    targets = { "astrotibs.villagenames.village.MapGenVillageVN", "astrotibs.villagenames.village.StructureVillageVN",
        "astrotibs.villagenames.village.StructureVillageVN$VNComponent" },
    remap = false)
public abstract class VillageBiomeMixin {

    @Unique
    private static volatile Map.Entry<String[], Map<?, ?>> chunker$rules;

    // These callers only read the parsed biome map, so cache one snapshot per class instead of re-parsing for every
    // village piece.
    @WrapOperation(
        method = { "func_75047_a(II)Z", "canSpawnStructureAtCoords(II)Z", "populateVillageFields",
            "getNextVillageStructureComponent", "generateAndAddRoadPiece" },
        at = @At(
            value = "INVOKE",
            target = "Lastrotibs/villagenames/config/village/VillageGeneratorConfigHandler;unpackBiomes([Ljava/lang/String;)Ljava/util/Map;"),
        require = 0)
    private static Map<?, ?> chunker$biomes(String[] rules, Operation<Map<?, ?>> unpack) {
        if (!ChunkAccess.generating() || rules == null) return unpack.call((Object) rules);
        var cached = chunker$rules;
        if (cached != null && Arrays.equals(cached.getKey(), rules)) return cached.getValue();
        var snapshot = rules.clone();
        var parsed = unpack.call((Object) snapshot);
        chunker$rules = Map.entry(snapshot, parsed);
        return parsed;
    }
}
