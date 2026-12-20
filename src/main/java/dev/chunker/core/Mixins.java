package dev.chunker.core;

import com.gtnewhorizon.gtnhmixins.builders.IMixins;
import com.gtnewhorizon.gtnhmixins.builders.MixinBuilder;

import cpw.mods.fml.common.Loader;
import dev.chunker.integration.Mods;

public enum Mixins implements IMixins {

    FLAT_TERRAIN(new MixinBuilder().addCommonMixins("FlatTerrainMixin")
        .setPhase(Phase.EARLY)),
    INITIAL_TERRAIN(new MixinBuilder().addCommonMixins("InitialSectionMixin", "InitialChunkMixin")
        .setPhase(Phase.EARLY)),
    ORE_VEINS(new MixinBuilder().addCommonMixins("OreVeinMixin")
        .setPhase(Phase.EARLY)),
    RWG_TERRAIN(new MixinBuilder().addCommonMixins("RwgTerrainMixin", "RwgLandformMixin", "RwgBiomeMixin")
        .addRequiredMod(Mods.RWG2)
        .setApplyIf(Mixins::supportsRwgTerrain)
        .setPhase(Phase.LATE)),
    RWG_VINES(new MixinBuilder().addCommonMixins("RwgRiversMixin", "RwgVinesMixin")
        .addRequiredMod(Mods.RWG2)
        .addRequiredMod(Mods.ET_FUTURUM)
        .setApplyIf(Mixins::supportsRwgTerrain)
        .setPhase(Phase.LATE)),
    ROXY(new MixinBuilder()
        .addClientMixins(
            "ModernTerrainMixin",
            "RoxyCommandMixin",
            "CaptureQueueMixin",
            "LegacyModelsAccessor",
            "ConnectedTexturesAccessor",
            "VisualConnectionsAccessor")
        .addRequiredMod(Mods.ROXY)
        .setPhase(Phase.LATE)),
    ROXY_OCCLUSION(new MixinBuilder().addClientMixins("RenderSectionMixin", "RenderSectionManagerMixin")
        .addRequiredMod(Mods.ROXY)
        .addRequiredMod(Mods.ANGELICA)
        .setPhase(Phase.LATE)),
    DISTANT_HORIZONS(new MixinBuilder().addClientMixins("DistantGenerationMixin", "DistantWorldMixin")
        .addRequiredMod(Mods.DISTANT_HORIZONS)
        .setPhase(Phase.LATE)),
    NEB_TRANSFER(new MixinBuilder().addClientMixins("PacketAggregatorMixin")
        .addRequiredMod(Mods.NEB)
        .setPhase(Phase.LATE));

    private final MixinBuilder builder;

    Mixins(MixinBuilder builder) {
        this.builder = builder;
    }

    private static boolean supportsRwgTerrain() {
        var mod = Loader.instance()
            .getIndexedModList()
            .get(Mods.RWG2.getID());
        if (mod == null) return false;
        return switch (mod.getVersion()) {
            case "2.0.9", "2.0.10" -> true;
            default -> false;
        };
    }

    @Override
    public MixinBuilder getBuilder() {
        return builder;
    }
}
