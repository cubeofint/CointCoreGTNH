package coint.events;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.server.S3FPacketCustomPayload;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.gtnewhorizon.gtnhlib.eventbus.EventBusSubscriber;

import coint.CointConfig;
import coint.cluster.ClusterHomes;
import coint.cluster.ClusterService;
import coint.epochsync.EpochRegistry;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import io.netty.buffer.Unpooled;
import serverutils.ServerUtilitiesPermissions;
import serverutils.lib.data.Universe;
import serverutils.ranks.Rank;
import serverutils.ranks.Ranks;

@EventBusSubscriber
public final class TabRankSorter {

    private static final String CHANNEL = "SU|TabUD";
    private static final String DONOR_PREFIX_NODE = "serverutilities.chat.donor_prefix";
    private static final String SORT_KEY = "cointTabOrder";
    private static final int UPDATE_INTERVAL_TICKS = 20;
    private static final int[] DEFAULT_ORDER = { 1, -1, -1, -1 };

    private static final Set<String> STAFF_RANKS = new HashSet<>();
    private static final Set<String> DONOR_RANKS = new HashSet<>();
    private static final Set<String> PROGRESS_RANKS = new HashSet<>();

    static {
        STAFF_RANKS.add("head");
        STAFF_RANKS.add("admin");
        STAFF_RANKS.add("hmoderator");
        STAFF_RANKS.add("moderator");
        STAFF_RANKS.add("helper");
        STAFF_RANKS.add("lmd");
        STAFF_RANKS.add("media");
        STAFF_RANKS.add("events");
        STAFF_RANKS.add("owner");
        STAFF_RANKS.add("mod");

        DONOR_RANKS.add("singularity");
        DONOR_RANKS.add("fusion");
        DONOR_RANKS.add("quantum");
        DONOR_RANKS.add("plutonium");
        DONOR_RANKS.add("uranium");
        DONOR_RANKS.add("thorium");

        PROGRESS_RANKS.add("stargateowner");
        PROGRESS_RANKS.add("uxv");
        PROGRESS_RANKS.add("umv");
        PROGRESS_RANKS.add("uiv");
        PROGRESS_RANKS.add("uev");
        PROGRESS_RANKS.add("uhv");
        PROGRESS_RANKS.add("uv");
        PROGRESS_RANKS.add("zpm");
        PROGRESS_RANKS.add("luv");
        PROGRESS_RANKS.add("iv");
        PROGRESS_RANKS.add("ev");
        PROGRESS_RANKS.add("hv");
        PROGRESS_RANKS.add("mv");
        PROGRESS_RANKS.add("lv");
        PROGRESS_RANKS.add("steam");
        PROGRESS_RANKS.add("stone");
        PROGRESS_RANKS.add("bravebro");
    }

    private static int ticks;
    private static final Map<UUID, Snapshot> sent = new HashMap<>();

    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.player instanceof EntityPlayerMP player)) return;
        Snapshot snapshot = buildSnapshot(collectLines(), home(player));
        sendSnapshot(player, snapshot, new HashSet<>());
        sent.put(player.getUniqueID(), snapshot);
    }

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        sent.remove(event.player.getUniqueID());
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (++ticks < UPDATE_INTERVAL_TICKS) return;
        ticks = 0;
        if (Ranks.INSTANCE == null) return;

        List<TabLine> lines = collectLines();
        Map<String, Snapshot> byHome = new HashMap<>();
        for (var forgePlayer : Universe.get()
            .getOnlinePlayers()) {
            EntityPlayerMP viewer = forgePlayer.getPlayer();
            if (viewer == null) continue;
            Snapshot snapshot = byHome.computeIfAbsent(home(viewer), node -> buildSnapshot(lines, node));
            Snapshot previous = sent.put(viewer.getUniqueID(), snapshot);
            if (previous != null && snapshot.state.equals(previous.state)) continue;
            Set<String> removedCustom = previous == null ? new HashSet<>() : new HashSet<>(previous.customNames);
            removedCustom.removeAll(snapshot.customNames);
            sendSnapshot(viewer, snapshot, removedCustom);
        }
    }

    private static String home(EntityPlayerMP viewer) {
        String home = ClusterService.isRunning() ? ClusterHomes.homeOf(viewer.getUniqueID()) : null;
        return home == null ? ClusterService.nodeId() : home;
    }

    private static List<TabLine> collectLines() {
        List<TabLine> lines = new ArrayList<>();
        Set<String> localNames = new HashSet<>();
        if (Ranks.INSTANCE != null) {
            for (var forgePlayer : Universe.get()
                .getOnlinePlayers()) {
                EntityPlayerMP player = forgePlayer.getPlayer();
                if (player != null) {
                    PlayerEntry entry = createEntry(player);
                    localNames.add(entry.name.toLowerCase(Locale.ROOT));
                    lines.add(new TabLine(entry.name, ClusterService.nodeId(), buildDisplayName(entry), order(entry)));
                }
            }
        }
        for (Map.Entry<String, String> remote : ClusterService.remoteTab()
            .entrySet()) {
            String name = remote.getKey();
            if (localNames.contains(name.toLowerCase(Locale.ROOT))) continue;
            lines.add(
                new TabLine(
                    name,
                    ClusterService.remoteTabNode(name),
                    "§7[" + remote.getValue() + "] §r" + ClusterService.remoteFormattedName(name),
                    remoteOrder(ClusterService.remoteTabDisplay(name))));
        }
        return lines;
    }

    private static int nodeOrder(String node, String home, String hub) {
        if (node.equalsIgnoreCase(hub)) return 3;
        if (node.equalsIgnoreCase(home)) return 0;
        if (node.equalsIgnoreCase("alpha")) return 1;
        return 2;
    }

    private static Snapshot buildSnapshot(List<TabLine> lines, String home) {
        String hub = CointConfig.cluster.hubNodeId.trim();
        if (hub.isEmpty()) hub = "hub";
        String hubId = hub;
        List<TabLine> entries = new ArrayList<>(lines);
        entries.sort((a, b) -> {
            int compare = Integer.compare(nodeOrder(a.node, home, hubId), nodeOrder(b.node, home, hubId));
            if (compare != 0) return compare;
            compare = a.node.compareToIgnoreCase(b.node);
            if (compare != 0) return compare;
            for (int i = 0; i < a.order.length; i++) {
                compare = Integer.compare(b.order[i], a.order[i]);
                if (compare != 0) return compare;
            }
            return a.name.compareToIgnoreCase(b.name);
        });

        JsonObject sortPacket = new JsonObject();
        sortPacket.addProperty("action", "sort");
        JsonArray order = new JsonArray();

        JsonObject updatePacket = new JsonObject();
        updatePacket.addProperty("action", "update");
        JsonObject players = new JsonObject();
        Set<String> customNames = new HashSet<>();
        for (TabLine entry : entries) {
            // Override SU's chat-derived name for everyone, including players without a donor/staff rank.
            // Otherwise their optional team prefix leaks into the local tab list.
            JsonObject playerData = new JsonObject();
            playerData.addProperty("displayName", entry.display);
            players.add(entry.name, playerData);
            customNames.add(entry.name);
            order.add(new JsonPrimitive(entry.name));
        }
        sortPacket.add("order", order);
        updatePacket.add("players", players);

        String sortJson = sortPacket.toString();
        String updateJson = updatePacket.toString();
        return new Snapshot(sortJson, updateJson, customNames, sortJson + '\n' + updateJson);
    }

    private static int[] order(PlayerEntry entry) {
        int privilege = entry.category == 3 ? entry.staffPriority : entry.category == 2 ? entry.donorPriority : -1;
        int tie = entry.category == 3 ? entry.donorPriority : entry.category == 1 ? entry.otherPriority : -1;
        return new int[] { entry.category, privilege, entry.progressPriority, tie };
    }

    /** A vanilla chat component with optional sort metadata for newer cluster nodes. */
    public static String clusterDisplay(EntityPlayerMP player) {
        PlayerEntry entry = createEntry(player);
        JsonArray rank = new JsonArray();
        for (int priority : order(entry)) rank.add(new JsonPrimitive(priority));
        JsonObject display = new JsonObject();
        display.addProperty("text", buildDisplayName(entry));
        display.add(SORT_KEY, rank);
        return display.toString();
    }

    private static int[] remoteOrder(String json) {
        if (json == null) return DEFAULT_ORDER;
        try {
            JsonArray rank = new JsonParser().parse(json)
                .getAsJsonObject()
                .getAsJsonArray(SORT_KEY);
            if (rank == null || rank.size() != DEFAULT_ORDER.length) return DEFAULT_ORDER;
            int[] priorities = new int[rank.size()];
            for (int i = 0; i < priorities.length; i++) priorities[i] = rank.get(i)
                .getAsInt();
            return priorities;
        } catch (RuntimeException ignored) {
            return DEFAULT_ORDER;
        }
    }

    private static PlayerEntry createEntry(EntityPlayerMP player) {
        String name = player.getCommandSenderName();
        int staffPriority = -1;
        int donorPriority = -1;
        int progressPriority = -1;
        int otherPriority = -1;
        Rank staffRank = null;
        Rank donorRank = null;
        Rank progressRank = null;

        try {
            for (Rank rank : Ranks.INSTANCE.getPlayerRank(player)
                .getActualParents()) {
                String id = rank.getId();
                if (id == null) continue;

                String normalized = id.toLowerCase(Locale.ROOT);
                int priority = rank.getPriority();

                if (STAFF_RANKS.contains(normalized)) {
                    if (priority > staffPriority) {
                        staffPriority = priority;
                        staffRank = rank;
                    }
                    continue;
                }

                if (DONOR_RANKS.contains(normalized)) {
                    if (priority > donorPriority) {
                        donorPriority = priority;
                        donorRank = rank;
                    }
                    continue;
                }

                if (PROGRESS_RANKS.contains(normalized)
                    || EpochRegistry.INST != null && EpochRegistry.INST.isEpoch(id)) {
                    if (priority > progressPriority) {
                        progressPriority = priority;
                        progressRank = rank;
                    }
                    continue;
                }

                if (!rank.getLocalPermission(ServerUtilitiesPermissions.CHAT_NAME_FORMAT)
                    .isEmpty()) {
                    otherPriority = Math.max(otherPriority, priority);
                }
            }
        } catch (Exception ignored) {}

        int category;
        Rank primaryRank;
        if (staffPriority >= 0) {
            category = 3;
            primaryRank = staffRank;
        } else if (donorPriority >= 0) {
            category = 2;
            primaryRank = donorRank;
        } else {
            category = 1;
            primaryRank = null;
        }

        return new PlayerEntry(
            player,
            name,
            category,
            staffPriority,
            donorPriority,
            progressPriority,
            otherPriority,
            primaryRank,
            progressRank);
    }

    public static String formattedName(EntityPlayerMP player) {
        return buildDisplayName(createEntry(player));
    }

    private static String buildDisplayName(PlayerEntry entry) {
        String prefix = getPrimaryPrefix(entry.primaryRank);
        String progress = getProgressPrefix(entry.progressRank);
        StringBuilder name = new StringBuilder();

        if (!prefix.isEmpty()) {
            name.append(prefix)
                .append(' ');
        }

        if (!progress.isEmpty()) {
            name.append(progress)
                .append(' ');
        }

        name.append("§r")
            .append(entry.name)
            .append("§r");

        return coint.cosmetic.Cosmetics.formatName(entry.player, name.toString());
    }

    private static String getPrimaryPrefix(Rank rank) {
        if (rank == null) return "";

        String prefix = normalizeFormatting(rank.getLocalPermission(DONOR_PREFIX_NODE));
        if (!prefix.isEmpty()) return ensureReset(prefix);

        String id = rank.getId();
        if (id == null) return "";

        return switch (id.toLowerCase(Locale.ROOT)) {
            case "head" -> "§6§l[Куратор]§r";
            case "admin" -> "§4[A]§r";
            case "hmoderator" -> "§9[H. Mod]§r";
            case "moderator", "mod" -> "§9[Mod]§r";
            case "helper" -> "§b[Helper]§r";
            case "lmd" -> "§5[LMD]§r";
            case "media" -> "§a[Media]§r";
            case "owner" -> "§4§l[Owner]§r";
            case "fusion" -> "§c[§lF§r§c]§r";
            case "singularity" -> "§5[SG]§r";
            case "quantum" -> "§e[Q]§r";
            case "plutonium" -> "§b[P]§r";
            case "uranium" -> "§2[U]§r";
            case "thorium" -> "§7[Th]§r";
            default -> "§7[" + id + "]§r";
        };
    }

    private static String getProgressPrefix(Rank rank) {
        if (rank == null) return "";
        String format = normalizeFormatting(rank.getLocalPermission(ServerUtilitiesPermissions.CHAT_NAME_FORMAT));
        if (format.isEmpty()) return "";

        int nameIndex = format.indexOf("{name}");
        if (nameIndex >= 0) {
            format = format.substring(0, nameIndex);
        }

        return ensureReset(
            format.replace("<", "")
                .replace(">", "")
                .replaceAll(":\\s*$", "")
                .trim());
    }

    private static String normalizeFormatting(String value) {
        if (value == null || value.isEmpty()) return "";
        return value.replace('&', '§')
            .trim();
    }

    private static String ensureReset(String value) {
        if (value == null || value.isEmpty()) return "";
        return value.endsWith("§r") ? value : value + "§r";
    }

    private static void sendSnapshot(EntityPlayerMP viewer, Snapshot snapshot, Set<String> removedCustom) {
        if (viewer == null || viewer.playerNetServerHandler == null) return;
        send(viewer, snapshot.sortJson);
        if (!snapshot.customNames.isEmpty()) {
            send(viewer, snapshot.updateJson);
        }
        if (!removedCustom.isEmpty()) {
            JsonObject removePacket = new JsonObject();
            removePacket.addProperty("action", "remove");
            JsonArray players = new JsonArray();
            for (String name : removedCustom) {
                players.add(new JsonPrimitive(name));
            }
            removePacket.add("players", players);
            send(viewer, removePacket.toString());
        }
    }

    private static void send(EntityPlayerMP viewer, String json) {
        if (viewer == null || viewer.playerNetServerHandler == null) return;
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        PacketBuffer buffer = new PacketBuffer(Unpooled.copiedBuffer(bytes));
        viewer.playerNetServerHandler.sendPacket(new S3FPacketCustomPayload(CHANNEL, buffer));
    }

    private static final class PlayerEntry {

        private final EntityPlayerMP player;

        private final String name;
        private final int category;
        private final int staffPriority;
        private final int donorPriority;
        private final int progressPriority;
        private final int otherPriority;
        private final Rank primaryRank;
        private final Rank progressRank;

        private PlayerEntry(EntityPlayerMP player, String name, int category, int staffPriority, int donorPriority,
            int progressPriority, int otherPriority, Rank primaryRank, Rank progressRank) {
            this.player = player;
            this.name = name;
            this.category = category;
            this.staffPriority = staffPriority;
            this.donorPriority = donorPriority;
            this.progressPriority = progressPriority;
            this.otherPriority = otherPriority;
            this.primaryRank = primaryRank;
            this.progressRank = progressRank;
        }
    }

    private static final class TabLine {

        private final String name, node, display;
        private final int[] order;

        private TabLine(String name, String node, String display, int[] order) {
            this.name = name;
            this.node = node;
            this.display = display;
            this.order = order;
        }
    }

    private static final class Snapshot {

        private final String sortJson;
        private final String updateJson;
        private final Set<String> customNames;
        private final String state;

        private Snapshot(String sortJson, String updateJson, Set<String> customNames, String state) {
            this.sortJson = sortJson;
            this.updateJson = updateJson;
            this.customNames = customNames;
            this.state = state;
        }
    }
}
