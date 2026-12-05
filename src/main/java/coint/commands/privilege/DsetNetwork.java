package coint.commands.privilege;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import net.minecraft.block.Block;
import net.minecraft.command.CommandException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.network.NetworkManager;

import com.github.bsideup.jabel.Desugar;
import com.gtnewhorizon.gtnhlib.eventbus.EventBusSubscriber;

import coint.CointConfig;
import coint.CointCore;
import coint.cluster.ClusterHomes;
import coint.supply.SupplyServerTasks;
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

/** Building menu protocol. Every action is revalidated by the normal building command. */
@EventBusSubscriber
public final class DsetNetwork {

    private static final String NAME = "cointdset";
    private static final int MAX_BLOCKS_IN_PALETTE = 4096;
    private static final int MAX_REGISTRY_NAME = 128;
    private static final Set<NetworkManager> supported = Collections
        .synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<NetworkManager> pending = Collections
        .synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static SimpleNetworkWrapper channel;
    private static String[] paletteExtras;
    private static List<PaletteBlock> cachedPalette = Collections.emptyList();

    private DsetNetwork() {}

    public static void init() {
        if (channel != null) return;
        channel = NetworkRegistry.INSTANCE.newSimpleChannel(NAME);
        channel.registerMessage(Update.Handler.class, Update.class, 0, Side.CLIENT);
        channel.registerMessage(Request.Handler.class, Request.class, 1, Side.SERVER);
    }

    @SubscribeEvent
    public static void registration(FMLNetworkEvent.CustomPacketRegistrationEvent<?> event) {
        if (!event.registrations.contains(NAME)) return;
        if ("REGISTER".equals(event.operation)) supported.add(event.manager);
        else supported.remove(event.manager);
    }

    public static boolean supported(NetworkManager manager) {
        return manager != null && manager.isChannelOpen() && supported.contains(manager);
    }

    private static NetworkManager connection(EntityPlayerMP player) {
        return player.playerNetServerHandler == null ? null : player.playerNetServerHandler.netManager;
    }

    private static boolean allowed(EntityPlayerMP player) {
        return CommandDset.hasAccess(player) && !ClusterHomes.isGuest(player);
    }

    public static void announce(EntityPlayerMP player) {
        if (supported(connection(player))) {
            channel.sendTo(new Update(allowed(player), false, "", null, Collections.emptyList()), player);
        }
    }

    static void refresh(EntityPlayerMP player, String message) {
        if (supported(connection(player))) send(player, false, message);
    }

    private static void send(EntityPlayerMP player, boolean open, String message) {
        boolean available = allowed(player);
        channel.sendTo(
            new Update(
                available,
                available && open,
                message,
                available ? CommandDset.state(player) : null,
                available && open ? palette() : Collections.emptyList()),
            player);
    }

    static void reset() {
        paletteExtras = null;
        cachedPalette = Collections.emptyList();
    }

    static List<PaletteBlock> palette() {
        String[] extras = CointConfig.building.extraBlocks;
        if (Arrays.equals(paletteExtras, extras)) return cachedPalette;
        List<PaletteBlock> blocks = new ArrayList<>();
        for (Object key : Block.blockRegistry.getKeys()) {
            if (!(key instanceof String id) || id.length() > MAX_REGISTRY_NAME) continue;
            Block block = Block.getBlockFromName(id);
            if (block == null) continue;
            Item item = Item.getItemFromBlock(block);
            if (item == null && block != Blocks.air) continue;
            int variants = item != null && item.getHasSubtypes() ? 16 : 1;
            int mask = 0;
            for (int meta = 0; meta < variants; meta++) {
                if (CommandDset.building(block, meta)) mask |= 1 << meta;
            }
            if (mask != 0) blocks.add(new PaletteBlock(id, mask));
        }
        blocks.sort(java.util.Comparator.comparing(PaletteBlock::id, String.CASE_INSENSITIVE_ORDER));
        paletteExtras = extras.clone();
        cachedPalette = Collections.unmodifiableList(blocks.subList(0, Math.min(blocks.size(), MAX_BLOCKS_IN_PALETTE)));
        return cachedPalette;
    }

    public enum Action {
        OPEN,
        POS1,
        POS2,
        FILL,
        UNDO,
        CANCEL
    }

    public static void request(Action action, String block, int meta) {
        channel.sendToServer(new Request(action, block, meta));
    }

    @Desugar
    public record PaletteBlock(String id, int metadataMask) {}

    @Desugar
    public record State(int[] first, int[] second, int volume, int limit, boolean active, boolean canUndo) {}

    public static final class Update implements IMessage {

        public boolean available, open;
        public String message = "";
        public State state;
        public List<PaletteBlock> palette = Collections.emptyList();

        public Update() {}

        private Update(boolean available, boolean open, String message, State state, List<PaletteBlock> palette) {
            this.available = available;
            this.open = open;
            this.message = message;
            this.state = state;
            this.palette = palette;
        }

        @Override
        public void toBytes(ByteBuf buffer) {
            buffer.writeBoolean(available);
            buffer.writeBoolean(open);
            ByteBufUtils.writeUTF8String(buffer, message);
            buffer.writeBoolean(state != null);
            if (state != null) {
                writePoint(buffer, state.first());
                writePoint(buffer, state.second());
                buffer.writeInt(state.volume());
                buffer.writeInt(state.limit());
                buffer.writeBoolean(state.active());
                buffer.writeBoolean(state.canUndo());
            }
            buffer.writeShort(palette.size());
            for (PaletteBlock block : palette) {
                ByteBufUtils.writeUTF8String(buffer, block.id());
                buffer.writeShort(block.metadataMask());
            }
        }

        @Override
        public void fromBytes(ByteBuf buffer) {
            available = buffer.readBoolean();
            open = buffer.readBoolean();
            message = ByteBufUtils.readUTF8String(buffer);
            if (buffer.readBoolean()) {
                state = new State(
                    readPoint(buffer),
                    readPoint(buffer),
                    buffer.readInt(),
                    buffer.readInt(),
                    buffer.readBoolean(),
                    buffer.readBoolean());
            }
            int size = buffer.readUnsignedShort();
            if (size > MAX_BLOCKS_IN_PALETTE) throw new IllegalArgumentException("Invalid building palette size");
            List<PaletteBlock> blocks = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                blocks.add(new PaletteBlock(ByteBufUtils.readUTF8String(buffer), buffer.readUnsignedShort()));
            }
            palette = blocks;
        }

        private static void writePoint(ByteBuf buffer, int[] point) {
            buffer.writeBoolean(point != null);
            if (point != null) for (int value : point) buffer.writeInt(value);
        }

        private static int[] readPoint(ByteBuf buffer) {
            return buffer.readBoolean() ? new int[] { buffer.readInt(), buffer.readInt(), buffer.readInt() } : null;
        }

        public static final class Handler implements IMessageHandler<Update, IMessage> {

            @Override
            public IMessage onMessage(Update update, MessageContext context) {
                CointCore.proxy.receiveDset(
                    context.getClientHandler()
                        .getNetworkManager(),
                    update);
                return null;
            }
        }
    }

    public static final class Request implements IMessage {

        private Action action;
        private String block = "";
        private int meta;

        public Request() {}

        private Request(Action action, String block, int meta) {
            this.action = action;
            this.block = block;
            this.meta = meta;
        }

        @Override
        public void fromBytes(ByteBuf buffer) {
            int id = buffer.readUnsignedByte();
            Action[] actions = Action.values();
            if (id >= actions.length) return;
            action = actions[id];
            if (action == Action.FILL) {
                block = ByteBufUtils.readUTF8String(buffer);
                meta = buffer.readUnsignedByte();
            }
        }

        @Override
        public void toBytes(ByteBuf buffer) {
            buffer.writeByte(action.ordinal());
            if (action == Action.FILL) {
                ByteBufUtils.writeUTF8String(buffer, block);
                buffer.writeByte(meta);
            }
        }

        public static final class Handler implements IMessageHandler<Request, IMessage> {

            @Override
            public IMessage onMessage(Request request, MessageContext context) {
                EntityPlayerMP player = context.getServerHandler().playerEntity;
                NetworkManager manager = connection(player);
                if (request.action == null || !supported(manager) || !pending.add(manager)) return null;
                SupplyServerTasks.run(() -> {
                    try {
                        if (connection(player) == manager && supported(manager)) handle(player, request);
                    } catch (RuntimeException error) {
                        CointCore.LOG.error("[Dset] Could not handle building menu action", error);
                    } finally {
                        pending.remove(manager);
                    }
                });
                return null;
            }
        }
    }

    static void handle(EntityPlayerMP player, Request request) {
        String message = "";
        if (!allowed(player)) {
            send(player, false, "Нет доступа к стройке на этом сервере");
            return;
        }
        if (request.action != Action.OPEN) {
            try {
                message = CommandDset.execute(player, operation(request));
            } catch (CommandException error) {
                message = error.getMessage();
            }
        }
        send(player, request.action == Action.OPEN, message);
    }

    private static String operation(Request request) {
        return switch (request.action) {
            case POS1 -> "pos1";
            case POS2 -> "pos2";
            case UNDO -> "undo";
            case CANCEL -> "cancel";
            case FILL -> {
                int colon = request.block.indexOf(':');
                if (colon < 1 || request.block.lastIndexOf(':') != colon
                    || request.block.length() > MAX_REGISTRY_NAME
                    || request.meta > 15) {
                    throw new CommandException("Выберите блок из списка");
                }
                yield request.block + ":" + request.meta;
            }
            case OPEN -> throw new IllegalArgumentException("Opening the palette is not an edit");
        };
    }
}
