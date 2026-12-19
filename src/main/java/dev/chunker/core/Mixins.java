package dev.chunker.core;

import com.gtnewhorizon.gtnhmixins.builders.IMixins;
import com.gtnewhorizon.gtnhmixins.builders.MixinBuilder;

import dev.chunker.integration.Mods;

public enum Mixins implements IMixins {

    FLAT_TERRAIN(new MixinBuilder().addCommonMixins("FlatTerrainMixin")
        .setPhase(Phase.EARLY)),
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

    @Override
    public MixinBuilder getBuilder() {
        return builder;
    }
}
