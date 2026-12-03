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
import net.minecraft.nbt.NBTSizeTracker;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.DimensionManager;

import com.github.bsideup.jabel.Desugar;

import coint.integration.BackpackTransfer;
import coint.migration.MigrationExporter;
import coint.migration.MigrationGuard;
import coint.migration.MigrationImporter;
import serverutils.invsee.inventories.IModdedInventory;
import serverutils.lib.data.ForgePlayer;
import serverutils.lib.data.Universe;

/** Access from the server thread of the node that owns this copy of the inventory. */
public final class PlayerInventoryAccess {

    public static final String TRANSFER_RECEIPTS = "cointcore_inv_transfers";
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
    private final String backpackId;

    private PlayerInventoryAccess(EntityPlayerMP player, InventorySection section, IInventory inventory,
        IModdedInventory provider) throws IOException {
        this.player = player;
        this.section = section;
        this.inventory = inventory;
        this.file = playerFile(player.getUniqueID(), player.getCommandSenderName(), section);
        this.data = null;
        this.backpackId = null;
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
        this(file, data, section, provider, provider == null ? null : provider.createInventory(null, 0), null);
    }

    private PlayerInventoryAccess(Path file, NBTTagCompound data, InventorySection section, IModdedInventory provider,
        IInventory layout, String backpackId) throws IOException {
        this.player = null;
        this.section = section;
        this.inventory = layout;
        this.extraMainSlots = 0;
        this.file = file;
        this.data = data;
        this.backpackId = backpackId;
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
                fields.removeTag(binding.slotKey());
                fields.removeTag("Count");
                slots[slot] = new SlotData(stack, fields);
            }
        }
        for (int i = 0; i < slots.length; i++) if (slots[i] == null) slots[i] = SlotData.EMPTY;
    }

    static PlayerInventoryAccess read(UUID target, String name, InventorySection section) throws IOException {
        IModdedInventory provider = section.provider();
        if (section.modded() && provider == null) return null;
        if (section == InventorySection.PERSONAL_BACKPACK) return personalBackpack(target, provider);
        for (Object online : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            if (online instanceof EntityPlayerMP player && target.equals(player.getUniqueID())) {
                IInventory inventory = provider != null ? provider.loadOnlineInventory(player)
                    : section == InventorySection.MAIN ? player.inventory : player.getInventoryEnderChest();
                return inventory == null ? null : new PlayerInventoryAccess(player, section, inventory, provider);
            }
        }
        if (Files.notExists(playerFile(target, name, InventorySection.MAIN))) return null;
        if (section == InventorySection.BAUBLES) {
            ForgePlayer known = Universe.get()
                .getPlayer(target);
            String exactName = known == null ? name : known.getName();
            if (exactName == null || !exactName.matches("[A-Za-z0-9_.-]{1,32}")) return null;
            Path file = playerFile(target, exactName, section);
            Path source = Files.notExists(file) ? file.resolveSibling(exactName + ".baubback") : file;
            NBTTagCompound stored = Files.notExists(source) ? new NBTTagCompound() : readData(source);
            // Loading from the fallback still saves to the primary file and keeps the backup available.
            return new PlayerInventoryAccess(file, stored, section, provider);
        }
        Path file = playerFile(target, name, section);
        NBTTagCompound stored = readData(file);
        if (section == InventorySection.ADVENTURE_BACKPACK) {
            IInventory bag = InventoryBackpacks.adventureInventory(stored);
            return bag == null ? null : new PlayerInventoryAccess(file, stored, section, provider, bag, null);
        }
        return new PlayerInventoryAccess(file, stored, section, provider);
    }

    private static PlayerInventoryAccess personalBackpack(UUID target, IModdedInventory provider) throws IOException {
        String player = target.toString();
        if (!BackpackTransfer.exists("Player", player)) return null;
        NBTTagCompound owner = BackpackTransfer.load("Player", player);
        NBTTagCompound bag = owner.getCompoundTag("personalBackpack")
            .getCompoundTag("tag");
        if (!bag.hasKey(BackpackTransfer.UID, 8)) return null;
        String id = BackpackTransfer.uuid(bag.getString(BackpackTransfer.UID));
        if (!BackpackTransfer.exists("Backpack", id)) return null;
        NBTTagCompound stored = BackpackTransfer.load("Backpack", id);
        int size = stored.getInteger("size");
        if (size < 1 || size > MAX_SLOTS || !stored.hasKey("backpackInventories", 10))
            throw new IOException("Invalid personal backpack inventory");
        return new PlayerInventoryAccess(
            backpackFile(id),
            stored,
            InventorySection.PERSONAL_BACKPACK,
            provider,
            provider.createInventory(null, size),
            id);
    }

    private static Path backpackFile(String id) throws IOException {
        File root = DimensionManager.getCurrentSaveRootDirectory();
        if (root == null) throw new IOException("World directory unavailable");
        return root.toPath()
            .resolve("backpacks/backpacks")
            .resolve(BackpackTransfer.uuid(id) + ".dat");
    }

    private static Path playerFile(UUID id, String name, InventorySection section) throws IOException {
        File root = DimensionManager.getCurrentSaveRootDirectory();
        if (root == null) throw new IOException("World directory unavailable");
        String fileName = id + ".dat";
        if (section == InventorySection.BAUBLES) {
            if (name == null || !name.matches("[A-Za-z0-9_.-]{1,32}")) throw new IOException("Invalid player name");
            fileName = name + ".baub";
        }
        return root.toPath()
            .resolve("playerdata")
            .resolve(fileName);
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
            if (online instanceof EntityPlayerMP player) {
                if (player.openContainer instanceof LocalView view && view.cointcore$views(target))
                    return "Этот инвентарь открыт через локальный /inv view.";
                if (target.equals(player.getUniqueID()) && InventoryBackpacks.hasOpenContainer(player))
                    return "Владелец сейчас использует рюкзак. Повторите после закрытия рюкзака.";
            }
        }
        return null;
    }

    public interface LocalView {

        boolean cointcore$views(UUID target);
    }

    public interface BaubleReceipts {

        NBTTagCompound cointcore$transferReceipts();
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
            case PERSONAL_BACKPACK -> java.util.Collections
                .singletonList(new SavedList(compound(data, "backpackInventories"), "backpack", 0, size, 0, "slot"));
            case ADVENTURE_BACKPACK -> {
                NBTTagCompound wearable = compound(compound(data, "wearable"), "tag");
                yield java.util.Collections
                    .singletonList(new SavedList(compound(wearable, "wearableData"), "inventory", 0, size, 0));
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

    private Slot[] describeSlots(IModdedInventory provider) throws IOException {
        if (provider == null) return null;
        Slot[] result = new Slot[slots.length];
        int visible = 0;
        for (int i = 0; i < result.length; i++) {
            int x = 18 * (visible % 9), y = 18 * (visible / 9);
            result[i] = section == InventorySection.ADVENTURE_BACKPACK
                ? InventoryBackpacks.adventureSlot(inventory, i, x, y)
                : provider.getSlot(player, inventory, i, x, y);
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
        return current(previous, from) && current(previous, to);
    }

    boolean current(Snapshot previous, int slot) {
        return previous != null && player == previous.player
            && Objects.equals(file, previous.file)
            && slots.length == previous.slots.length
            && slotAvailable(slot)
            && slots[slot].same(previous.slots[slot]);
    }

    int takeable(int slot, boolean half) {
        if (!slotAvailable(slot) || !canTake(slot)) return 0;
        SlotData state = slots[slot];
        if (!state.valid() || state.stack() == null) return 0;
        int size = state.stack().stackSize;
        return half ? (int) ((size + 1L) / 2) : size;
    }

    int space(int slot, ItemStack stack) {
        if (!slotAvailable(slot) || !slots[slot].valid()) return 0;
        ItemStack existing = slots[slot].stack();
        if (existing != null && (!stack.isStackable() || !stack.isItemEqual(existing)
            || !ItemStack.areItemStackTagsEqual(stack, existing))) return 0;
        return Math.max(0, capacity(slot, stack) - (existing == null ? 0 : existing.stackSize));
    }

    private static final int MAX_SLOT_NBT = 8 * 1024 * 1024;

    byte[] describe(int slot) throws IOException {
        NBTTagCompound encoded = transferSnapshot(slot);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CompressedStreamTools.writeCompressed(encoded, out);
        if (out.size() > MAX_SLOT_NBT / 2) throw new IOException("Slot exceeds transfer limit");
        return out.toByteArray();
    }

    boolean matches(int slot, byte[] expected) throws IOException {
        return slotAvailable(slot) && transferSnapshot(slot).equals(decodeSlot(expected));
    }

    private NBTTagCompound transferSnapshot(int slot) throws IOException {
        NBTTagCompound encoded = slots[slot].describe();
        NBTTagCompound bags = new NBTTagCompound();
        BackpackTransfer.capture(encoded, bags);
        if (!bags.hasNoTags()) encoded.setTag("coint_inv_bags", bags);
        if (backpackId != null) encoded.setString("coint_inv_storage", backpackId);
        return encoded;
    }

    static ItemStack originalStack(byte[] expected) throws IOException {
        NBTTagCompound tag = decodeSlot(expected);
        ItemStack stack = ItemStack.loadItemStackFromNBT(tag);
        if (stack == null) throw new IOException("Missing original transfer item");
        stack.stackSize = tag.getInteger("Count");
        return stack;
    }

    private static NBTTagCompound decodeSlot(byte[] expected) throws IOException {
        if (expected == null || expected.length > MAX_SLOT_NBT / 2) throw new IOException("Invalid slot snapshot");
        return CompressedStreamTools.func_152457_a(expected, new NBTSizeTracker(MAX_SLOT_NBT));
    }

    static boolean applied(InventoryTransferStore.SlotRef ref, byte[] snapshot, String receipt) throws IOException {
        InventorySection section = ref.section();
        Path saved = section == InventorySection.PERSONAL_BACKPACK
            ? backpackFile(decodeSlot(snapshot).getString("coint_inv_storage"))
            : playerFile(ref.player(), ref.name(), section);
        if (Files.notExists(saved)) return false;
        NBTTagCompound data = readData(saved);
        NBTTagCompound root = section == InventorySection.BAUBLES || section == InventorySection.PERSONAL_BACKPACK
            ? data
            : data.getCompoundTag("ForgeData");
        return root.getCompoundTag(TRANSFER_RECEIPTS)
            .getBoolean(receipt);
    }

    boolean flushBackpackReceipt(String receipt) throws IOException {
        if (backpackId == null || !data.getCompoundTag(TRANSFER_RECEIPTS)
            .getBoolean(receipt)) return false;
        BackpackTransfer.save("Backpack", backpackId, data);
        BackpackTransfer.flush();
        BackpackTransfer.verify("Backpack", backpackId, data);
        return true;
    }

    void take(int slot, int amount, String receipt) throws IOException {
        replace(slot, slots[slot].withCount(slots[slot].stack().stackSize - amount), receipt);
    }

    void put(int slot, ItemStack stack, int amount, String receipt) throws IOException {
        SlotData previous = slots[slot];
        SlotData after = previous.stack() == null ? SlotData.newStack(stack, player == null)
            .withCount(amount) : previous.withCount(previous.stack().stackSize + amount);
        replace(slot, after, receipt);
    }

    private NBTTagCompound receipts() {
        if (player != null && section == InventorySection.BAUBLES) {
            return inventory instanceof BaubleReceipts baubles ? baubles.cointcore$transferReceipts() : null;
        }
        NBTTagCompound root;
        if (player != null) root = player.getEntityData();
        else if (section == InventorySection.BAUBLES || section == InventorySection.PERSONAL_BACKPACK) root = data;
        else {
            root = data.getCompoundTag("ForgeData");
            data.setTag("ForgeData", root);
        }
        NBTTagCompound receipts = root.getCompoundTag(TRANSFER_RECEIPTS);
        root.setTag(TRANSFER_RECEIPTS, receipts);
        return receipts;
    }

    /** A transfer receipt and the changed slot must reach disk in the same file replacement. */
    private void replace(int slot, SlotData after, String receipt) throws IOException {
        NBTTagCompound receipts = receipts();
        if (receipts == null) throw new IOException("Live mod inventory cannot persist a receipt");
        if (player == null) {
            receipts.setBoolean(receipt, true);
            save(slot, -1, after, SlotData.EMPTY);
            slots[slot] = after;
            return;
        }
        try {
            inventory.setInventorySlotContents(inventoryIndex(slot), after.copyStack());
            if (!sameLiveStack(slot, after)) throw new IOException("The inventory rejected the new stack");
            inventory.markDirty();
            receipts.setBoolean(receipt, true);
            NBTTagCompound stored = new NBTTagCompound();
            if (section == InventorySection.BAUBLES) {
                if (!Files.notExists(file)) stored = readData(file);
                NBTTagList list = new NBTTagList();
                for (int i = 0; i < slots.length; i++) {
                    ItemStack stack = inventory.getStackInSlot(i);
                    if (stack != null) SlotData.newStack(stack, true)
                        .append(list, i);
                }
                stored.setTag("Baubles.Inventory", list);
                stored.setTag(TRANSFER_RECEIPTS, receipts);
            } else {
                player.writeToNBT(stored);
                boolean valid = false;
                for (SavedList binding : savedLists(stored, section, slots.length)) {
                    if (binding.contains(slot) && binding.hasStack(slot, after.stack())) valid = true;
                }
                if (!valid || !stored.getCompoundTag("ForgeData")
                    .getCompoundTag(TRANSFER_RECEIPTS)
                    .getBoolean(receipt)) throw new IOException("Player save did not contain the new inventory state");
            }
            writeData(file, stored);
        } catch (IOException | RuntimeException | LinkageError failure) {
            receipts.removeTag(receipt);
            try {
                inventory.setInventorySlotContents(inventoryIndex(slot), slots[slot].copyStack());
                inventory.markDirty();
            } catch (RuntimeException | LinkageError rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
        slots[slot] = after;
        player.inventoryContainer.detectAndSendChanges();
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
        if (backpackId == null) writeData(file, data);
        else {
            BackpackTransfer.save("Backpack", backpackId, data);
            BackpackTransfer.flush();
            BackpackTransfer.verify("Backpack", backpackId, data);
        }
    }

    private static void writeData(Path file, NBTTagCompound data) throws IOException {
        Files.createDirectories(file.getParent());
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
    private record SavedList(NBTTagCompound parent, String key, int first, int count, int firstStoredSlot,
        String slotKey) {

        SavedList(NBTTagCompound parent, String key, int first, int count, int firstStoredSlot) {
            this(parent, key, first, count, firstStoredSlot, "Slot");
        }

        NBTTagList read() throws IOException {
            NBTTagList list = parent.getTagList(key, 10);
            if (parent.hasKey(key) && list != parent.getTag(key)) throw new IOException("Unexpected " + key);
            return list;
        }

        int index(NBTTagCompound raw) {
            if (!raw.hasKey(slotKey, 99)) return -1;
            int stored = raw.getByte(slotKey) & 255;
            return first + stored - firstStoredSlot;
        }

        boolean contains(int slot) {
            return slot >= first && slot < first + count;
        }

        boolean hasStack(int slot, ItemStack expected) throws IOException {
            NBTTagList list = read();
            for (int i = 0; i < list.tagCount(); i++) {
                NBTTagCompound tag = list.getCompoundTagAt(i);
                if (index(tag) == slot)
                    return ItemStack.areItemStacksEqual(expected, ItemStack.loadItemStackFromNBT(tag));
            }
            return expected == null;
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
            if (contains(from)) source.append(after, firstStoredSlot + from - first, slotKey);
            if (contains(to)) destination.append(after, firstStoredSlot + to - first, slotKey);
            parent.setTag(key, after);
        }
    }

    @Desugar
    record SlotData(ItemStack stack, NBTTagCompound fields) {

        private static final SlotData EMPTY = new SlotData(null, null);

        static SlotData newStack(ItemStack stack, boolean saved) {
            ItemStack copy = stack.copy();
            if (!saved) return new SlotData(copy, null);
            NBTTagCompound fields = copy.writeToNBT(new NBTTagCompound());
            fields.removeTag("Count");
            return new SlotData(copy, fields);
        }

        NBTTagCompound describe() {
            NBTTagCompound tag = fields == null ? new NBTTagCompound() : (NBTTagCompound) fields.copy();
            if (stack != null) {
                if (fields == null) stack.copy()
                    .writeToNBT(tag);
                tag.setInteger("Count", stack.stackSize);
            }
            return tag;
        }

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
            append(list, slot, "Slot");
        }

        void append(NBTTagList list, int slot, String slotKey) {
            if (stack == null) return;
            NBTTagCompound raw = (NBTTagCompound) fields.copy();
            raw.setByte(slotKey, (byte) slot);
            raw.setByte("Count", (byte) stack.stackSize);
            list.appendTag(raw);
        }
    }
}
