package coint.cluster;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.UUID;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.DimensionManager;

import com.github.bsideup.jabel.Desugar;

import coint.migration.MigrationExporter;
import coint.migration.MigrationGuard;
import coint.migration.MigrationImporter;

/** Access from the server thread of the node that owns this copy of the inventory. */
public final class PlayerInventoryAccess {

    private static final int STORAGE_SLOTS = 36;
    static final int MAIN_SLOTS = STORAGE_SLOTS + 4;
    static final int ENDER_SLOTS = 27;

    final EntityPlayerMP player;
    final SlotData[] slots;
    private final IInventory inventory;
    private final int extraMainSlots;
    private final Path file;
    private final NBTTagCompound data;
    private final String listKey;

    private PlayerInventoryAccess(EntityPlayerMP player, boolean ender) {
        this.player = player;
        this.file = null;
        this.data = null;
        this.listKey = null;
        inventory = ender ? player.getInventoryEnderChest() : player.inventory;
        extraMainSlots = ender ? 0 : player.inventory.mainInventory.length - STORAGE_SLOTS;
        slots = new SlotData[size(ender)];
        for (int i = 0; i < slots.length; i++) {
            ItemStack stack = inventory.getStackInSlot(inventoryIndex(i));
            slots[i] = new SlotData(stack == null ? null : stack.copy(), null);
        }
    }

    private PlayerInventoryAccess(Path file, NBTTagCompound data, boolean ender) throws IOException {
        this.player = null;
        this.inventory = null;
        this.extraMainSlots = 0;
        this.file = file;
        this.data = data;
        listKey = ender ? "EnderItems" : "Inventory";
        slots = new SlotData[size(ender)];
        NBTTagList list = data.getTagList(listKey, 10);
        if (data.hasKey(listKey) && list != data.getTag(listKey)) throw new IOException("Unexpected " + listKey);
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound raw = list.getCompoundTagAt(i);
            int slot = slot(raw, ender);
            if (slot < 0 || slot >= slots.length) continue;
            if (slots[slot] != null) throw new IOException("Repeated inventory slot " + slot);
            ItemStack stack = ItemStack.loadItemStackFromNBT(raw);
            NBTTagCompound fields = (NBTTagCompound) raw.copy();
            fields.removeTag("Slot");
            fields.removeTag("Count");
            slots[slot] = new SlotData(stack, fields);
        }
        for (int i = 0; i < slots.length; i++) if (slots[i] == null) slots[i] = SlotData.EMPTY;
    }

    static PlayerInventoryAccess read(UUID target, boolean ender) throws IOException {
        for (Object online : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            if (online instanceof EntityPlayerMP player && target.equals(player.getUniqueID())) {
                return new PlayerInventoryAccess(player, ender);
            }
        }
        File root = DimensionManager.getCurrentSaveRootDirectory();
        if (root == null) throw new IOException("World directory unavailable");
        Path file = root.toPath()
            .resolve("playerdata")
            .resolve(target + ".dat");
        if (Files.notExists(file)) return null;
        try (FileInputStream in = new FileInputStream(file.toFile())) {
            return new PlayerInventoryAccess(file, CompressedStreamTools.readCompressed(in), ender);
        }
    }

    /** Recheck this fence immediately before changing slots. */
    static String writeBlock(UUID target) {
        if (ClusterPlayerResets.blocked(target.toString()) || MigrationGuard.loginReason(target) != null
            || MigrationExporter.isRunning()
            || MigrationImporter.isRunning()) return "Инвентарь занят переносом или сбросом данных.";
        for (Object online : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            if (online instanceof EntityPlayerMP moderator && moderator.openContainer instanceof LocalView view
                && view.cointcore$views(target)) return "Этот инвентарь открыт через локальный /inv view.";
        }
        return null;
    }

    public interface LocalView {

        boolean cointcore$views(UUID target);
    }

    static int size(boolean ender) {
        return ender ? ENDER_SLOTS : MAIN_SLOTS;
    }

    private static int slot(NBTTagCompound raw, boolean ender) {
        if (!raw.hasKey("Slot", 99)) return -1;
        int id = raw.getByte("Slot") & 255;
        if (ender || id < STORAGE_SLOTS) return id;
        return id >= 100 && id <= 103 ? id - 64 : -1;
    }

    private int inventoryIndex(int slot) {
        // Backhand appends its offhand to mainInventory, shifting the live armor slots.
        return slot < STORAGE_SLOTS ? slot : slot + extraMainSlots;
    }

    @Desugar
    record Snapshot(IInventory inventory, SlotData[] slots) {}

    Snapshot snapshot() {
        return new Snapshot(inventory, slots);
    }

    boolean current(Snapshot previous, int from, int to) {
        return inventory == previous.inventory && slots[from].same(previous.slots[from])
            && slots[to].same(previous.slots[to]);
    }

    /**
     * Returns feedback for the attempted edit. The same two stacks remain in this inventory after a successful edit.
     */
    String move(int from, int to, boolean half) throws IOException {
        SlotData source = slots[from];
        SlotData destination = slots[to];
        if (source.stack() == null || !source.valid() || !destination.valid()) return "Этот слот недоступен.";
        SlotData afterSource;
        SlotData afterDestination;
        int count = source.stack().stackSize;
        if (destination.stack() != null && !source.mergeable(destination)) {
            if (half || count > capacity(to, source.stack())
                || destination.stack().stackSize > capacity(from, destination.stack()))
                return "Предметы не помещаются в выбранные слоты.";
            afterSource = destination;
            afterDestination = source;
        } else {
            int existing = destination.stack() == null ? 0 : destination.stack().stackSize;
            int amount = (int) Math
                .min(half ? (count + 1L) / 2 : count, capacity(to, source.stack()) - (long) existing);
            if (amount <= 0) return "В этот слот больше не помещается предметов.";
            afterSource = source.withCount(count - amount);
            afterDestination = source.withCount(existing + amount);
        }
        if (player != null) {
            inventory.setInventorySlotContents(inventoryIndex(from), afterSource.copyStack());
            inventory.setInventorySlotContents(inventoryIndex(to), afterDestination.copyStack());
            inventory.markDirty();
        } else {
            save(from, to, afterSource, afterDestination);
        }
        slots[from] = afterSource;
        slots[to] = afterDestination;
        return "Изменение сохранено.";
    }

    private int capacity(int slot, ItemStack stack) {
        if (slots.length == MAIN_SLOTS && slot >= STORAGE_SLOTS) {
            return stack.getItem()
                .isValidArmor(stack, MAIN_SLOTS - 1 - slot, player) ? 1 : 0;
        }
        int limit = inventory == null ? 64 : inventory.getInventoryStackLimit();
        return Math.min(stack.getMaxStackSize(), limit);
    }

    private void save(int from, int to, SlotData source, SlotData destination) throws IOException {
        NBTTagList before = data.getTagList(listKey, 10);
        NBTTagList after = new NBTTagList();
        boolean ender = slots.length == ENDER_SLOTS;
        for (int i = 0; i < before.tagCount(); i++) {
            NBTTagCompound raw = before.getCompoundTagAt(i);
            int slot = slot(raw, ender);
            if (slot != from && slot != to) after.appendTag(raw);
        }
        source.append(after, from);
        destination.append(after, to);
        data.setTag(listKey, after);
        Path temp = Files.createTempFile(file.getParent(), "coint-inv-", ".tmp");
        try {
            // CompressedStreamTools closes the stream it wraps.
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            CompressedStreamTools.writeCompressed(data, bytes);
            try (FileOutputStream out = new FileOutputStream(temp.toFile())) {
                bytes.writeTo(out);
                out.getFD()
                    .sync();
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Desugar
    record SlotData(ItemStack stack, NBTTagCompound fields) {

        private static final SlotData EMPTY = new SlotData(null, null);

        boolean valid() {
            return stack == null ? fields == null : stack.getItem() != null && stack.stackSize > 0;
        }

        ItemStack copyStack() {
            return stack == null ? null : stack.copy();
        }

        boolean same(SlotData other) {
            return Objects.equals(fields, other.fields) && ItemStack.areItemStacksEqual(stack, other.stack);
        }

        boolean mergeable(SlotData other) {
            return stack.isStackable() && stack.isItemEqual(other.stack)
                && ItemStack.areItemStackTagsEqual(stack, other.stack)
                && Objects.equals(fields, other.fields);
        }

        SlotData withCount(int count) {
            if (count == 0) return EMPTY;
            ItemStack copy = stack.copy();
            copy.stackSize = count;
            return new SlotData(copy, fields);
        }

        void append(NBTTagList list, int slot) {
            if (stack == null) return;
            NBTTagCompound raw = (NBTTagCompound) fields.copy();
            raw.setByte("Slot", (byte) (slot < STORAGE_SLOTS ? slot : slot + 64));
            raw.setByte("Count", (byte) stack.stackSize);
            list.appendTag(raw);
        }
    }
}
