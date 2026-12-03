package coint.cluster;

import cpw.mods.fml.common.Loader;
import serverutils.invsee.inventories.AdventureBackpackInv;
import serverutils.invsee.inventories.BaublesInventory;
import serverutils.invsee.inventories.GalacticraftInventory;
import serverutils.invsee.inventories.IModdedInventory;
import serverutils.invsee.inventories.MinecraftBackpackInv;
import serverutils.invsee.inventories.TiCInventory;

public enum InventorySection {

    MAIN(0, "Инвентарь"),
    ENDER(1, "Эндер-сундук"),
    BAUBLES(2, "Baubles"),
    GALACTICRAFT(3, "Galacticraft"),
    TINKERS(4, "TiC Bag & Accessories"),
    PERSONAL_BACKPACK(5, "Личный рюкзак"),
    ADVENTURE_BACKPACK(6, "Носимый Adventure Backpack");

    public final int id;
    public final String label;

    InventorySection(int id, String label) {
        this.id = id;
        this.label = label;
    }

    public static InventorySection byId(int id) {
        return switch (id) {
            case 0 -> MAIN;
            case 1 -> ENDER;
            case 2 -> BAUBLES;
            case 3 -> GALACTICRAFT;
            case 4 -> TINKERS;
            case 5 -> PERSONAL_BACKPACK;
            case 6 -> ADVENTURE_BACKPACK;
            default -> throw new IllegalArgumentException("Invalid inventory section " + id);
        };
    }

    public boolean modded() {
        return this != MAIN && this != ENDER;
    }

    IModdedInventory provider() {
        return switch (this) {
            case BAUBLES -> Loader.isModLoaded("Baubles") ? new BaublesInventory() : null;
            case GALACTICRAFT -> Loader.isModLoaded("GalacticraftCore") ? new GalacticraftInventory() : null;
            case TINKERS -> Loader.isModLoaded("TConstruct") ? new TiCInventory() : null;
            case PERSONAL_BACKPACK -> Loader.isModLoaded("Backpack") ? new MinecraftBackpackInv() : null;
            case ADVENTURE_BACKPACK -> Loader.isModLoaded("adventurebackpack") ? new AdventureBackpackInv() : null;
            default -> null;
        };
    }
}
