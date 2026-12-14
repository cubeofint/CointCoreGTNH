package coint;

import com.gtnewhorizon.gtnhmixins.builders.ITargetMod;
import com.gtnewhorizon.gtnhmixins.builders.TargetModBuilder;

public enum TargetMod implements ITargetMod {

    AE2FLUIDCRAFT("ae2fc"),
    APPLIEDENERGISTICS2("appliedenergistics2"),
    BACKPACK("Backpack"),
    BAUBLES("Baubles"),
    BETTERQUESTING("betterquesting"),
    BLOODMAGIC("AWWayofTime"),
    BOTANIA("Botania"),
    CROPSNH("cropsnh"),
    ENDERIO("EnderIO"),
    FORESTRY("Forestry"),
    GALACTICRAFT("GalacticraftCore"),
    GENDUSTRY("gendustry"),
    GREGTECH("gregtech"),
    HARVESTCRAFT("harvestcraft"),
    HEE("HardcoreEnderExpansion"),
    JABBA("JABBA"),
    HODGEPODGE("hodgepodge"),
    MATTERMANIPULATOR("matter-manipulator"),
    NOTENOUGHITEMS("NotEnoughItems"),
    OPENCOMPUTERS("OpenComputers"),
    PERSONALSPACE("personalspace"),
    SERVERUTILITIES("serverutilities"),
    STRUCTURECOMPAT("structurecompat"),
    THAUMCRAFT("Thaumcraft"),
    THAUMICEXPLORATION("ThaumicExploration"),
    WORLDEDIT("worldedit");

    private final TargetModBuilder builder;

    TargetMod(String modId) {
        this.builder = new TargetModBuilder().setModId(modId);
    }

    @Override
    public TargetModBuilder getBuilder() {
        return builder;
    }
}
