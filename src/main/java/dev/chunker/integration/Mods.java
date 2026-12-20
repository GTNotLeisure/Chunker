package dev.chunker.integration;

import com.gtnewhorizon.gtnhlib.util.data.IMod;
import com.gtnewhorizon.gtnhmixins.builders.ITargetMod;
import com.gtnewhorizon.gtnhmixins.builders.TargetModBuilder;

import cpw.mods.fml.common.Loader;

public enum Mods implements IMod, ITargetMod {

    ROXY("roxy"),
    DISTANT_HORIZONS("distanthorizons"),
    ANGELICA("angelica"),
    NEB("neb"),
    RWG2("rwg2"),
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
