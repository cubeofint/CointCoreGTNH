package coint.cluster;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTSizeTracker;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.network.NetworkManager;

import com.github.bsideup.jabel.Desugar;
import com.gtnewhorizon.gtnhlib.eventbus.EventBusSubscriber;

import coint.CointCore;
import coint.trade.TradeItems;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.ByteBufUtils;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;
import io.netty.buffer.ByteBuf;

@EventBusSubscriber
public final class InventoryNetwork {

    private static final String NAME = "cointinv2";
    private static final String OWN_NAME = "cointinvself";
    public static final int OWN_SLOTS = 128;
    static final int CLOSE = -1;
    static final int NATIVE = -2;
    static final int MAX_NODES = 64;
    private static final int MAX_PREVIEW_BYTES = 20_000;
    private static final int MAX_PREVIEW_NBT = 2 * 1024 * 1024;
    private static final Set<NetworkManager> clients = Collections
        .synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<NetworkManager> ownClients = Collections
        .synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static SimpleNetworkWrapper channel;
    private static SimpleNetworkWrapper ownChannel;

    private InventoryNetwork() {}

    public static void init() {
        if (channel != null) return;
        channel = NetworkRegistry.INSTANCE.newSimpleChannel(NAME);
        channel.registerMessage(Update.Handler.class, Update.class, 0, Side.CLIENT);
        channel.registerMessage(Action.Handler.class, Action.class, 1, Side.SERVER);
        ownChannel = NetworkRegistry.INSTANCE.newSimpleChannel(OWN_NAME);
        ownChannel.registerMessage(OwnUpdate.Handler.class, OwnUpdate.class, 0, Side.CLIENT);
        ownChannel.registerMessage(OwnAction.Handler.class, OwnAction.class, 1, Side.SERVER);
    }

    @SubscribeEvent
    public static void registration(FMLNetworkEvent.CustomPacketRegistrationEvent<?> event) {
        if (event.side != Side.SERVER) return;
        boolean register = "REGISTER".equals(event.operation);
        if (event.registrations.contains(NAME)) setRegistered(clients, event.manager, register);
        if (event.registrations.contains(OWN_NAME)) setRegistered(ownClients, event.manager, register);
    }

    private static void setRegistered(Set<NetworkManager> registered, NetworkManager manager, boolean enabled) {
        if (enabled) registered.add(manager);
        else registered.remove(manager);
    }

    static boolean supports(EntityPlayerMP player) {
        NetworkManager connection = PollNetwork.connection(player);
        return connection != null && connection.isChannelOpen() && clients.contains(connection);
    }

    static void send(EntityPlayerMP player, Update update) {
        channel.sendTo(update, player);
    }

    static boolean supportsOwn(EntityPlayerMP player) {
        return ownClients.contains(PollNetwork.connection(player));
    }

    static void sendOwn(EntityPlayerMP player, OwnUpdate update) {
        if (supportsOwn(player)) ownChannel.sendTo(update, player);
    }

    public static void request(UUID view, int node, InventorySection section) {
        channel.sendToServer(new Action(view, node, section, -1, -1, false));
    }

    public static void move(UUID view, int node, InventorySection section, int from, int to, boolean half) {
        channel.sendToServer(new Action(view, node, section, from, to, half));
    }

    public static void selectOwn(UUID view, InventorySection section) {
        ownChannel.sendToServer(new OwnAction(view, view, section, InventorySection.MAIN, -1, -1, -1, false));
    }

    public static void moveOwn(UUID view, UUID revision, InventorySection own, InventorySection target, int node,
        int from, int to, boolean half) {
        ownChannel.sendToServer(new OwnAction(view, revision, own, target, node, from, to, half));
    }

    public static void close(UUID view) {
        request(view, CLOSE, InventorySection.MAIN);
    }

    public static void nativeView(UUID view) {
        request(view, NATIVE, InventorySection.MAIN);
    }

    @Desugar
    public record Node(String name, boolean online) {}

    @Desugar
    public record SlotPreview(ItemStack stack, boolean occupied, boolean available, int x, int y) {}

    @Desugar
    public record Preview(SlotPreview[] slots, boolean online, boolean simplified) {}

    static byte[] preview(PlayerInventoryAccess inventory) throws IOException {
        byte[] full = encodePreview(inventory, false);
        return full.length <= MAX_PREVIEW_BYTES ? full : encodePreview(inventory, true);
    }

    private static byte[] encodePreview(PlayerInventoryAccess inventory, boolean simplified) throws IOException {
        NBTTagCompound snapshot = new NBTTagCompound();
        snapshot.setBoolean("online", inventory.player != null);
        snapshot.setBoolean("simplified", simplified);
        NBTTagList slots = new NBTTagList();
        for (int i = 0; i < inventory.slots.length; i++) {
            PlayerInventoryAccess.SlotData slot = inventory.slots[i];
            NBTTagCompound tag = new NBTTagCompound();
            Slot layout = inventory.moddedSlot(i);
            if (layout != null) {
                tag.setInteger("x", layout.xDisplayPosition);
                tag.setInteger("y", layout.yDisplayPosition);
            }
            if (!inventory.slotAvailable(i)) tag.setBoolean("hidden", true);
            if (!slot.valid()) tag.setBoolean("unknown", true);
            else if (slot.stack() != null) {
                ItemStack stack = slot.copyStack();
                if (simplified) stack.setTagCompound(null);
                stack.writeToNBT(tag);
                tag.setInteger("quantity", stack.stackSize);
                TradeItems.portable(tag);
            }
            slots.appendTag(tag);
        }
        snapshot.setTag("slots", slots);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CompressedStreamTools.writeCompressed(snapshot, out);
        return out.toByteArray();
    }

    public static Preview readPreview(byte[] data, InventorySection section) throws IOException {
        if (data.length == 0) return null;
        NBTTagCompound snapshot = CompressedStreamTools.func_152457_a(data, new NBTSizeTracker(MAX_PREVIEW_NBT));
        NBTTagList entries = snapshot.getTagList("slots", 10);
        int size = entries.tagCount();
        if (size < 1 || size > PlayerInventoryAccess.MAX_SLOTS
            || section == InventorySection.MAIN && size != PlayerInventoryAccess.MAIN_SLOTS
            || section == InventorySection.ENDER && size != PlayerInventoryAccess.ENDER_SLOTS)
            throw new IOException("Unexpected inventory size");
        SlotPreview[] slots = new SlotPreview[size];
        for (int i = 0; i < slots.length; i++) {
            NBTTagCompound tag = entries.getCompoundTagAt(i);
            boolean item = tag.hasKey("quantity", 3);
            ItemStack stack = item && tag.hasKey("in", 8) && TradeItems.localize(tag)
                ? ItemStack.loadItemStackFromNBT(tag)
                : null;
            if (stack != null) stack.stackSize = tag.getInteger("quantity");
            slots[i] = new SlotPreview(
                stack,
                item || tag.getBoolean("unknown"),
                !tag.getBoolean("hidden"),
                tag.getInteger("x"),
                tag.getInteger("y"));
        }
        return new Preview(slots, snapshot.getBoolean("online"), snapshot.getBoolean("simplified"));
    }

    public static final class Update implements IMessage {

        public UUID view;
        public boolean open, busy, ended;
        public InventorySection section;
        public String target, message;
        public int node;
        public List<Node> nodes;
        public byte[] slots;

        public Update() {}

        Update(UUID view, boolean open, boolean busy, InventorySection section, String target, String message, int node,
            List<Node> nodes, byte[] slots) {
            this.view = view;
            this.open = open;
            this.busy = busy;
            this.section = section;
            this.target = target;
            this.message = message;
            this.node = node;
            this.nodes = nodes;
            this.slots = slots == null ? new byte[0] : slots;
        }

        @Override
        public void toBytes(ByteBuf b) {
            writeUuid(b, view);
            b.writeBoolean(open)
                .writeBoolean(busy)
                .writeByte(section.id)
                .writeBoolean(ended)
                .writeByte(node);
            ByteBufUtils.writeUTF8String(b, target);
            ByteBufUtils.writeUTF8String(b, message);
            b.writeByte(nodes.size());
            for (Node entry : nodes) {
                ByteBufUtils.writeUTF8String(b, entry.name());
                b.writeBoolean(entry.online());
            }
            b.writeShort(slots.length)
                .writeBytes(slots);
        }

        @Override
        public void fromBytes(ByteBuf b) {
            view = readUuid(b);
            open = b.readBoolean();
            busy = b.readBoolean();
            section = InventorySection.byId(b.readUnsignedByte());
            ended = b.readBoolean();
            node = b.readUnsignedByte();
            target = ByteBufUtils.readUTF8String(b);
            message = ByteBufUtils.readUTF8String(b);
            int count = b.readUnsignedByte();
            if (count < 1 || count > MAX_NODES || node >= count) throw new IllegalArgumentException("Invalid nodes");
            nodes = new ArrayList<>(count);
            for (int i = 0; i < count; i++) nodes.add(new Node(ByteBufUtils.readUTF8String(b), b.readBoolean()));
            int size = b.readUnsignedShort();
            if (size > MAX_PREVIEW_BYTES || b.readableBytes() != size)
                throw new IllegalArgumentException("Invalid inventory preview size");
            slots = new byte[size];
            b.readBytes(slots);
        }

        public static final class Handler implements IMessageHandler<Update, IMessage> {

            @Override
            public IMessage onMessage(Update message, MessageContext context) {
                CointCore.proxy.receiveInventory(
                    context.getClientHandler()
                        .getNetworkManager(),
                    message);
                return null;
            }
        }
    }

    public static final class Action implements IMessage {

        UUID view;
        int node, from, to;
        InventorySection section;
        boolean half;

        public Action() {}

        private Action(UUID view, int node, InventorySection section, int from, int to, boolean half) {
            this.view = view;
            this.node = node;
            this.section = section;
            this.from = from;
            this.to = to;
            this.half = half;
        }

        @Override
        public void toBytes(ByteBuf b) {
            writeUuid(b, view);
            b.writeByte(node)
                .writeByte(section.id)
                .writeByte(from)
                .writeByte(to)
                .writeBoolean(half);
        }

        @Override
        public void fromBytes(ByteBuf b) {
            view = readUuid(b);
            node = b.readByte();
            section = InventorySection.byId(b.readUnsignedByte());
            from = b.readByte();
            to = b.readByte();
            half = b.readBoolean();
        }

        public static final class Handler implements IMessageHandler<Action, IMessage> {

            @Override
            public IMessage onMessage(Action message, MessageContext context) {
                EntityPlayerMP player = context.getServerHandler().playerEntity;
                ClusterInventories.receive(player, message);
                return null;
            }
        }
    }

    public static final class OwnUpdate implements IMessage {

        public UUID view, revision;
        public InventorySection section;
        public String message;
        public byte[] slots;

        public OwnUpdate() {}

        OwnUpdate(UUID view, UUID revision, InventorySection section, String message, byte[] slots) {
            this.view = view;
            this.revision = revision;
            this.section = section;
            this.message = message;
            this.slots = slots;
        }

        @Override
        public void toBytes(ByteBuf b) {
            writeUuid(b, view);
            writeUuid(b, revision);
            b.writeByte(section.id);
            ByteBufUtils.writeUTF8String(b, message);
            b.writeShort(slots.length)
                .writeBytes(slots);
        }

        @Override
        public void fromBytes(ByteBuf b) {
            view = readUuid(b);
            revision = readUuid(b);
            section = InventorySection.byId(b.readUnsignedByte());
            message = ByteBufUtils.readUTF8String(b);
            int size = b.readUnsignedShort();
            if (size > MAX_PREVIEW_BYTES || b.readableBytes() != size)
                throw new IllegalArgumentException("Invalid own inventory preview size");
            slots = new byte[size];
            b.readBytes(slots);
        }

        public static final class Handler implements IMessageHandler<OwnUpdate, IMessage> {

            @Override
            public IMessage onMessage(OwnUpdate message, MessageContext context) {
                CointCore.proxy.receiveOwnInventory(
                    context.getClientHandler()
                        .getNetworkManager(),
                    message);
                return null;
            }
        }
    }

    public static final class OwnAction implements IMessage {

        UUID view, revision;
        InventorySection section, target;
        int node, from, to;
        boolean half;

        public OwnAction() {}

        private OwnAction(UUID view, UUID revision, InventorySection section, InventorySection target, int node,
            int from, int to, boolean half) {
            this.view = view;
            this.revision = revision;
            this.section = section;
            this.target = target;
            this.node = node;
            this.from = from;
            this.to = to;
            this.half = half;
        }

        @Override
        public void toBytes(ByteBuf b) {
            writeUuid(b, view);
            writeUuid(b, revision);
            b.writeByte(section.id)
                .writeByte(target.id)
                .writeByte(node)
                .writeShort(from)
                .writeShort(to)
                .writeBoolean(half);
        }

        @Override
        public void fromBytes(ByteBuf b) {
            view = readUuid(b);
            revision = readUuid(b);
            section = InventorySection.byId(b.readUnsignedByte());
            target = InventorySection.byId(b.readUnsignedByte());
            node = b.readByte();
            from = b.readShort();
            to = b.readShort();
            half = b.readBoolean();
        }

        public static final class Handler implements IMessageHandler<OwnAction, IMessage> {

            @Override
            public IMessage onMessage(OwnAction message, MessageContext context) {
                ClusterInventories.receiveOwn(context.getServerHandler().playerEntity, message);
                return null;
            }
        }
    }

    private static void writeUuid(ByteBuf b, UUID uuid) {
        b.writeLong(uuid.getMostSignificantBits())
            .writeLong(uuid.getLeastSignificantBits());
    }

    private static UUID readUuid(ByteBuf b) {
        return new UUID(b.readLong(), b.readLong());
    }
}
