package dev.chunker.core;

import com.gtnewhorizon.gtnhmixins.builders.IMixins;
import com.gtnewhorizon.gtnhmixins.builders.MixinBuilder;

import cpw.mods.fml.common.Loader;
import dev.chunker.integration.Mods;

public enum Mixins implements IMixins {

    FLAT_TERRAIN(new MixinBuilder().addCommonMixins("FlatTerrainMixin")
        .setPhase(Phase.EARLY)),
    INITIAL_TERRAIN(new MixinBuilder()
        .addCommonMixins("InitialSectionMixin", "InitialChunkMixin", "NibbleReadMixin", "SkylightBatchMixin")
        .setPhase(Phase.EARLY)),
    TILE_LOOKUP(new MixinBuilder().addCommonMixins("TileLookupMixin", "PopulationReadMixin", "PopulationStageMixin")
        .setPhase(Phase.EARLY)),
    ANVIL_STORAGE(new MixinBuilder().addCommonMixins("AnvilStorageMixin")
        .setPhase(Phase.EARLY)),
    ORE_VEINS(new MixinBuilder().addCommonMixins("OreVeinMixin", "BuriedBlockMixin", "FeatureReadMixin")
        .setPhase(Phase.EARLY)),
    SECTION_LIGHT(new MixinBuilder()
        .addCommonMixins("SectionLightMixin", "LightSourceMixin", "LightSpreadMixin", "LightColumnMixin")
        .addRequiredMod(Mods.ARCHAIC_FIX)
        .setApplyIf(() -> "0.8.2".equals(version(Mods.ARCHAIC_FIX)))
        .setPhase(Phase.LATE)),
    CHUNK_LOOKUPS(new MixinBuilder().addCommonMixins("ChunkIndexMixin")
        .addRequiredMod(Mods.HODGEPODGE)
        .setApplyIf(() -> "2.7.227".equals(version(Mods.HODGEPODGE)))
        .setPhase(Phase.LATE)),
    BIOME_WEIGHTS(new MixinBuilder().addCommonMixins("BiomeWeightsMixin")
        .addRequiredMod(Mods.BIOMES_O_PLENTY)
        .setApplyIf(Mixins::supportsBiomeWeights)
        .setPhase(Phase.LATE)),
    COMPASS(new MixinBuilder().addCommonMixins("CompassScanMixin")
        .addRequiredMod(Mods.APPLIED_ENERGISTICS)
        .setApplyIf(() -> "rv3-beta-1104-GTNH".equals(version(Mods.APPLIED_ENERGISTICS)))
        .setPhase(Phase.LATE)),
    RWG_TERRAIN(
        new MixinBuilder().addCommonMixins("RwgTerrainMixin", "RwgLandformMixin", "RwgBiomeMixin", "RwgRegionMixin")
            .addRequiredMod(Mods.RWG2)
            .setApplyIf(Mixins::supportsRwgTerrain)
            .setPhase(Phase.LATE)),
    VILLAGE_STRUCTURES(new MixinBuilder().addCommonMixins("StructureBufferMixin", "VillageBiomeMixin")
        .addRequiredMod(Mods.VILLAGE_NAMES)
        .setApplyIf(() -> "4.5.22-GTNH".equals(version(Mods.VILLAGE_NAMES)))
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
    JOURNEYMAP(new MixinBuilder().addClientMixins("JourneyMapColorMixin")
        .addRequiredMod(Mods.JOURNEYMAP)
        .setApplyIf(() -> !isJourneyMap6())
        .setPhase(Phase.LATE)),
    WAYFARER(new MixinBuilder().addClientMixins("WayfarerColorMixin")
        .addRequiredMod(Mods.WAYFARER)
        .setPhase(Phase.LATE)),
    XAERO_WORLD_MAP(new MixinBuilder().addClientMixins("XaeroMapProcessorMixin")
        .addRequiredMod(Mods.XAERO_WORLD_MAP)
        .setPhase(Phase.LATE)),
    XAERO_MINIMAP(new MixinBuilder().addClientMixins("XaeroMinimapMixin")
        .addRequiredMod(Mods.XAERO_MINIMAP)
        .setPhase(Phase.LATE)),
    NEB_TRANSFER(new MixinBuilder().addClientMixins("PacketAggregatorMixin")
        .addRequiredMod(Mods.NEB)
        .setPhase(Phase.LATE));

    private final MixinBuilder builder;

    Mixins(MixinBuilder builder) {
        this.builder = builder;
    }

    private static String version(Mods target) {
        var mod = Loader.instance()
            .getIndexedModList()
            .get(target.getID());
        return mod == null ? "" : mod.getVersion();
    }

    public static boolean isJourneyMap6() {
        var version = version(Mods.JOURNEYMAP);
        return version.startsWith("6.") || version.contains("-6.");
    }

    private static boolean supportsRwgTerrain() {
        return switch (version(Mods.RWG2)) {
            case "2.0.9", "2.0.10" -> true;
            default -> false;
        };
    }

    private static boolean supportsBiomeWeights() {
        var mod = Loader.instance()
            .getIndexedModList()
            .get(Mods.BIOMES_O_PLENTY.getID());
        // Check the exact JAR name because FML reports version 2.1.0 for multiple Biomes O' Plenty builds with
        // different decorators.
        return mod != null && "2.1.0".equals(mod.getVersion())
            && mod.getSource() != null
            && mod.getSource()
                .getName()
                .equals("BiomesOPlenty-1.7.10-2.1.0.2308-universal.jar");
    }

    @Override
    public MixinBuilder getBuilder() {
        return builder;
    }
}
