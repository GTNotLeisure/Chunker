package dev.chunker.integration;

import com.gtnewhorizon.gtnhlib.util.data.IMod;
import com.gtnewhorizon.gtnhmixins.builders.ITargetMod;
import com.gtnewhorizon.gtnhmixins.builders.TargetModBuilder;

import cpw.mods.fml.common.Loader;

public enum Mods implements IMod, ITargetMod {

    ROXY("roxy"),
    JOURNEYMAP("journeymap"),
    WAYFARER("wayfarmap"),
    XAERO_WORLD_MAP("XaeroWorldMap"),
    XAERO_MINIMAP("XaeroMinimap"),
    DISTANT_HORIZONS("distanthorizons"),
    ANGELICA("angelica"),
    ARCHAIC_FIX("archaicfix"),
    APPLIED_ENERGISTICS("appliedenergistics2"),
    HODGEPODGE("hodgepodge"),
    GREGTECH("gregtech"),
    POSTEA("postea"),
    BIOMES_O_PLENTY("BiomesOPlenty"),
    NEB("neb"),
    RWG2("rwg2"),
    VILLAGE_NAMES("VillageNames"),
    ET_FUTURUM("etfuturum"),
    ENDLESS_IDS("endlessids");

    private final String modid;
    private final TargetModBuilder targetBuilder;

    Mods(String modid) {
        this.modid = modid;
        this.targetBuilder = new TargetModBuilder().setModId(modid);
    }

    @Override
    public TargetModBuilder getBuilder() {
        return targetBuilder;
    }

    @Override
    public boolean isModLoaded() {
        return Loader.isModLoaded(modid);
    }

    @Override
    public String getID() {
        return modid;
    }

    @Override
    public String getResourceLocation() {
        return modid;
    }
}
