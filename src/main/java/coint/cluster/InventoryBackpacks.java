package coint.cluster;

import java.io.IOException;
import java.lang.reflect.Constructor;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/** Adventure Backpack stores its slots inside the equipped stack in the regular player save. */
final class InventoryBackpacks {

    private static final String ADVENTURE_INVENTORY = "com.darkona.adventurebackpack.inventory.";

    private InventoryBackpacks() {}

    static IInventory adventureInventory(NBTTagCompound player) throws IOException {
        ItemStack bag = ItemStack.loadItemStackFromNBT(player.getCompoundTag("wearable"));
        if (bag == null) return null;
        try {
            Class<?> type = Class.forName("com.darkona.adventurebackpack.item.ItemAdventureBackpack");
            if (!type.isInstance(bag.getItem())) return null;
            return (IInventory) Class.forName(ADVENTURE_INVENTORY + "InventoryBackpack")
                .getConstructor(ItemStack.class)
                .newInstance(bag);
        } catch (ReflectiveOperationException e) {
            throw new IOException("Could not read the equipped Adventure Backpack", e);
        }
    }

    static Slot adventureSlot(IInventory bag, int index, int x, int y) throws IOException {
        String kind = index < 48 ? "SlotBackpack" : index < 50 ? "SlotTool" : "SlotFluid";
        try {
            Constructor<?> constructor = Class.forName(ADVENTURE_INVENTORY + kind)
                .getDeclaredConstructor(IInventory.class, int.class, int.class, int.class);
            constructor.setAccessible(true);
            return (Slot) constructor.newInstance(bag, index, x, y);
        } catch (ReflectiveOperationException e) {
            throw new IOException("Could not describe an Adventure Backpack slot", e);
        }
    }

    static boolean hasOpenContainer(EntityPlayerMP player) {
        if (player.openContainer == null) return false;
        String name = player.openContainer.getClass()
            .getName();
        return name.startsWith(ADVENTURE_INVENTORY) || name.startsWith("de.eydamos.backpack.");
    }
}
