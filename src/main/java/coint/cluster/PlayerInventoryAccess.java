package coint.cluster;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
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
import serverutils.invsee.inventories.IModdedInventory;
import serverutils.lib.data.ForgePlayer;
import serverutils.lib.data.Universe;

/** Access from the server thread of the node that owns this copy of the inventory. */
public final class PlayerInventoryAccess {

    private static final int STORAGE_SLOTS = 36;
    static final int MAIN_SLOTS = STORAGE_SLOTS + 4;
    static final int ENDER_SLOTS = 27;
    static final int MAX_SLOTS = 128;
    private static final int KNAPSACK_SLOTS = 27;
    private static final String GC_ITEMS = "ExtendedInventoryGC";

    final EntityPlayerMP player;
    final SlotData[] slots;
    private final InventorySection section;
    private final IInventory inventory;
    private final Slot[] moddedSlots;
    private final int extraMainSlots;
    private final Path file;
    private final NBTTagCompound data;
    private final List<SavedList> savedLists;

    private PlayerInventoryAccess(EntityPlayerMP player, InventorySection section, IInventory inventory,
        IModdedInventory provider) throws IOException {
        this.player = player;
        this.section = section;
        this.inventory = inventory;
        this.file = null;
        this.data = null;
        this.savedLists = java.util.Collections.emptyList();
        extraMainSlots = section == InventorySection.MAIN ? player.inventory.mainInventory.length - STORAGE_SLOTS : 0;
        slots = new SlotData[size(section, inventory)];
        moddedSlots = describeSlots(provider);
        for (int i = 0; i < slots.length; i++) {
            ItemStack stack = inventory.getStackInSlot(inventoryIndex(i));
            slots[i] = new SlotData(stack == null ? null : stack.copy(), null);
        }
    }

    private PlayerInventoryAccess(Path file, NBTTagCompound data, InventorySection section, IModdedInventory provider)
        throws IOException {
        this.player = null;
        this.section = section;
        this.inventory = provider == null ? null : provider.createInventory(null, 0);
        this.extraMainSlots = 0;
        this.file = file;
        this.data = data;
        slots = new SlotData[size(section, inventory)];
        moddedSlots = describeSlots(provider);
        savedLists = savedLists(data, section, slots.length);
        for (SavedList binding : savedLists) {
            NBTTagList list = binding.read();
            for (int i = 0; i < list.tagCount(); i++) {
                NBTTagCompound raw = list.getCompoundTagAt(i);
                int slot = binding.index(raw);
                if (!binding.contains(slot)) continue;
                if (slots[slot] != null) throw new IOException("Repeated inventory slot " + slot);
                ItemStack stack = ItemStack.loadItemStackFromNBT(raw);
                NBTTagCompound fields = (NBTTagCompound) raw.copy();
                fields.removeTag("Slot");
                fields.removeTag("Count");
                slots[slot] = new SlotData(stack, fields);
            }
        }
        for (int i = 0; i < slots.length; i++) if (slots[i] == null) slots[i] = SlotData.EMPTY;
    }

    static PlayerInventoryAccess read(UUID target, String name, InventorySection section) throws IOException {
        IModdedInventory provider = section.provider();
        if (section.modded() && provider == null) return null;
        for (Object online : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            if (online instanceof EntityPlayerMP player && target.equals(player.getUniqueID())) {
                IInventory inventory = provider != null ? provider.loadOnlineInventory(player)
                    : section == InventorySection.MAIN ? player.inventory : player.getInventoryEnderChest();
                return inventory == null ? null : new PlayerInventoryAccess(player, section, inventory, provider);
            }
        }
        File root = DimensionManager.getCurrentSaveRootDirectory();
        if (root == null) throw new IOException("World directory unavailable");
        Path playerData = root.toPath()
            .resolve("playerdata");
        Path file = playerData.resolve(target + ".dat");
        if (Files.notExists(file)) return null;
        if (section == InventorySection.BAUBLES) {
            ForgePlayer known = Universe.get()
                .getPlayer(target);
            String exactName = known == null ? name : known.getName();
            if (exactName == null || !exactName.matches("[A-Za-z0-9_.-]{1,32}")) return null;
            file = playerData.resolve(exactName + ".baub");
            Path source = Files.notExists(file) ? playerData.resolve(exactName + ".baubback") : file;
            NBTTagCompound stored = Files.notExists(source) ? new NBTTagCompound() : readData(source);
            // Loading from the fallback still saves to the primary file and keeps the backup available.
            return new PlayerInventoryAccess(file, stored, section, provider);
        }
        return new PlayerInventoryAccess(file, readData(file), section, provider);
    }

    private static NBTTagCompound readData(Path file) throws IOException {
        try (FileInputStream in = new FileInputStream(file.toFile())) {
            return CompressedStreamTools.readCompressed(in);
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

    private static int size(InventorySection section, IInventory inventory) throws IOException {
        int size = switch (section) {
            case MAIN -> MAIN_SLOTS;
            case ENDER -> ENDER_SLOTS;
            default -> inventory.getSizeInventory();
        };
        if (size < 1 || size > MAX_SLOTS) throw new IOException("Unsupported " + section + " size " + size);
        return size;
    }

    private static List<SavedList> savedLists(NBTTagCompound data, InventorySection section, int size)
        throws IOException {
        return switch (section) {
            case MAIN -> Arrays.asList(
                new SavedList(data, "Inventory", 0, STORAGE_SLOTS, 0),
                new SavedList(data, "Inventory", STORAGE_SLOTS, MAIN_SLOTS - STORAGE_SLOTS, 100));
            case ENDER -> java.util.Collections.singletonList(new SavedList(data, "EnderItems", 0, size, 0));
            case BAUBLES -> java.util.Collections.singletonList(new SavedList(data, "Baubles.Inventory", 0, size, 0));
            case GALACTICRAFT -> java.util.Collections.singletonList(galacticraftList(data, size));
            case TINKERS -> {
                NBTTagCompound tinkers = compound(data, "TConstruct");
                if (size <= KNAPSACK_SLOTS) throw new IOException("Missing TiC accessories");
                yield Arrays.asList(
                    new SavedList(tinkers, "Knapsack", 0, KNAPSACK_SLOTS, 0),
                    new SavedList(tinkers, "Inventory", KNAPSACK_SLOTS, size - KNAPSACK_SLOTS, 0));
            }
        };
    }

    private static SavedList galacticraftList(NBTTagCompound data, int size) throws IOException {
        SavedList current = new SavedList(data, GC_ITEMS, 0, size, 0);
        if (data.hasKey(GC_ITEMS)) return current;
        SavedList old = new SavedList(data, "Inventory", 0, size - 1, 200);
        NBTTagList entries = old.read();
        for (int i = 0; i < entries.tagCount(); i++) {
            if (old.contains(old.index(entries.getCompoundTagAt(i)))) return old;
        }
        NBTTagCompound olderStats = data.getCompoundTag("GCPlayerStats");
        if (olderStats.hasKey(GC_ITEMS)) {
            // Older ServerUtilities could save the list in this subtag. Galacticraft reads it at the root.
            NBTTagList stored = new SavedList(olderStats, GC_ITEMS, 0, size, 0).read();
            data.setTag(GC_ITEMS, stored);
            olderStats.removeTag(GC_ITEMS);
        }
        return current;
    }

    private static NBTTagCompound compound(NBTTagCompound parent, String key) throws IOException {
        if (parent.hasKey(key) && !parent.hasKey(key, 10)) throw new IOException("Unexpected " + key);
        NBTTagCompound child = parent.getCompoundTag(key);
        parent.setTag(key, child);
        return child;
    }

    private Slot[] describeSlots(IModdedInventory provider) {
        if (provider == null) return null;
        Slot[] result = new Slot[slots.length];
        int visible = 0;
        for (int i = 0; i < result.length; i++) {
            result[i] = provider.getSlot(player, inventory, i, 18 * (visible % 9), 18 * (visible / 9));
            if (result[i] != null) visible++;
        }
        return result;
    }

    Slot moddedSlot(int index) {
        return moddedSlots == null ? null : moddedSlots[index];
    }

    boolean slotAvailable(int slot) {
        if (slot < 0 || slot >= slots.length) return false;
        if (moddedSlots != null && moddedSlots[slot] == null) return false;
        for (SavedList binding : savedLists) if (binding.contains(slot)) return true;
        return player != null;
    }

    private int inventoryIndex(int slot) {
        // Backhand appends its offhand to mainInventory, shifting the live armor slots.
        return slot < STORAGE_SLOTS ? slot : slot + extraMainSlots;
    }

    @Desugar
    record Snapshot(EntityPlayerMP player, Path file, SlotData[] slots) {}

    Snapshot snapshot() {
        return new Snapshot(player, file, slots);
    }

    boolean current(Snapshot previous, int from, int to) {
        return player == previous.player && Objects.equals(file, previous.file)
            && slots.length == previous.slots.length
            && slots[from].same(previous.slots[from])
            && slots[to].same(previous.slots[to]);
    }

    /**
     * Returns feedback for the attempted edit. The same two stacks remain in this inventory after a successful edit.
     */
    String move(int from, int to, boolean half) throws IOException {
        SlotData source = slots[from];
        SlotData destination = slots[to];
        if (!slotAvailable(from) || !slotAvailable(to)
            || source.stack() == null
            || !source.valid()
            || !destination.valid()) return "Этот слот недоступен.";
        if (!canTake(from) || destination.stack() != null && !source.mergeable(destination) && !canTake(to))
            return "Предмет защищён правилами этого слота.";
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
            writeLive(from, to, afterSource, afterDestination);
        } else {
            save(from, to, afterSource, afterDestination);
        }
        slots[from] = afterSource;
        slots[to] = afterDestination;
        return "Изменение сохранено.";
    }

    private int capacity(int slot, ItemStack stack) {
        if (moddedSlots != null) {
            Slot nativeSlot = moddedSlots[slot];
            return nativeSlot.isItemValid(stack) ? Math.min(nativeSlot.getSlotStackLimit(), stack.getMaxStackSize())
                : 0;
        }
        if (section == InventorySection.MAIN && slot >= STORAGE_SLOTS) {
            return stack.getItem()
                .isValidArmor(stack, MAIN_SLOTS - 1 - slot, player) ? 1 : 0;
        }
        int limit = inventory == null ? 64 : inventory.getInventoryStackLimit();
        return Math.min(stack.getMaxStackSize(), limit);
    }

    private boolean canTake(int slot) {
        return player == null || moddedSlots == null || moddedSlots[slot].canTakeStack(player);
    }

    private void writeLive(int from, int to, SlotData source, SlotData destination) {
        try {
            inventory.setInventorySlotContents(inventoryIndex(from), source.copyStack());
            inventory.setInventorySlotContents(inventoryIndex(to), destination.copyStack());
            if (moddedSlots != null && (!sameLiveStack(from, source) || !sameLiveStack(to, destination)))
                throw new IllegalStateException("Modded inventory rejected one of the new slot contents");
            inventory.markDirty();
        } catch (RuntimeException failure) {
            // Modded inventory hooks may reject a write after the other slot has been changed.
            for (int slot : new int[] { from, to }) {
                try {
                    if (!sameLiveStack(slot, slots[slot]))
                        inventory.setInventorySlotContents(inventoryIndex(slot), slots[slot].copyStack());
                } catch (RuntimeException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        }
    }

    private boolean sameLiveStack(int slot, SlotData stack) {
        return ItemStack.areItemStacksEqual(stack.stack(), inventory.getStackInSlot(inventoryIndex(slot)));
    }

    private void save(int from, int to, SlotData source, SlotData destination) throws IOException {
        for (SavedList binding : savedLists) binding.replace(from, to, source, destination);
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
    private record SavedList(NBTTagCompound parent, String key, int first, int count, int firstStoredSlot) {

        NBTTagList read() throws IOException {
            NBTTagList list = parent.getTagList(key, 10);
            if (parent.hasKey(key) && list != parent.getTag(key)) throw new IOException("Unexpected " + key);
            return list;
        }

        int index(NBTTagCompound raw) {
            if (!raw.hasKey("Slot", 99)) return -1;
            int stored = raw.getByte("Slot") & 255;
            return first + stored - firstStoredSlot;
        }

        boolean contains(int slot) {
            return slot >= first && slot < first + count;
        }

        void replace(int from, int to, SlotData source, SlotData destination) throws IOException {
            if (!contains(from) && !contains(to)) return;
            NBTTagList before = read();
            NBTTagList after = new NBTTagList();
            for (int i = 0; i < before.tagCount(); i++) {
                NBTTagCompound raw = before.getCompoundTagAt(i);
                int index = index(raw);
                if (!contains(index) || index != from && index != to) after.appendTag(raw);
            }
            if (contains(from)) source.append(after, firstStoredSlot + from - first);
            if (contains(to)) destination.append(after, firstStoredSlot + to - first);
            parent.setTag(key, after);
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
            raw.setByte("Slot", (byte) slot);
            raw.setByte("Count", (byte) stack.stackSize);
            list.appendTag(raw);
        }
    }
}
