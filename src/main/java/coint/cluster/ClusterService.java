package coint.cluster;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.play.server.S38PacketPlayerListItem;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;

import com.gtnewhorizon.gtnhlib.eventbus.EventBusSubscriber;

import coint.CointConfig;
import coint.CointCore;
import coint.commands.DirectMessages;
import coint.integration.discord.DiscordEpochFormatter;
import coint.integration.discord.DiscordModerationWebhook;
import coint.util.ChatUtil;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import serverutils.lib.util.ServerUtils;

/**
 * Links this server with the other servers of the network through the shared database: says it is alive with its
 * players, carries global chat both ways, and keeps the players of the other servers in the tab list.
 *
 * <p>
 * The database is only touched on one worker thread. The server thread hands it snapshots and takes back what came,
 * so a slow or lost database never holds a tick.
 */
@EventBusSubscriber
public final class ClusterService {

    static final String KIND_PLAYER = "player";
    static final String KIND_DISCORD = "discord";
    static final String KIND_DM = "dm";
    static final String KIND_TPA = "tpa", KIND_TPA_OK = "tpaok";
    /** A finished AE2 craft a player follows, for him on another server. */
    static final String KIND_CRAFT = "craft";
    /** /tpl to a player on another server: his server notes where he stands and answers as for an accepted /tpa. */
    static final String KIND_TPL = "tpl";
    /** A command of an admin for a player on another server (/fly, /god, /heal, /nickfor), and what it answered. */
    static final String KIND_COMMAND = "cmd", KIND_COMMAND_REPLY = "cmdreply";
    /** A nickname set on one server, for the others. */
    static final String KIND_NICK = "nick";
    private static final int CHAT_BATCH = 100;
    /** How far below its last id a read starts again, for lines committed late. */
    private static final int CHAT_REREAD = 100;
    private static final int CHAT_KEEP_MINUTES = 10;
    private static final long PRUNE_EVERY_MS = 5 * 60_000L;
    private static final long ERROR_LOG_EVERY_MS = 60_000L;

    private static volatile boolean running;
    private static ExecutorService worker;
    private static ClusterDatabase database;
    private static String nodeId = "", displayName = "";

    /** What the worker brought back, to be applied on the server thread. */
    private static final Queue<Runnable> results = new ConcurrentLinkedQueue<>();
    private static final AtomicBoolean heartbeatInFlight = new AtomicBoolean();
    private static final AtomicBoolean pollInFlight = new AtomicBoolean();

    // Worker thread only.
    private static long chatReadFrom = -1;
    /** Lines up to this id were there before this server started. */
    private static long chatFloor;
    private static final Set<Long> shownChat = new LinkedHashSet<>();
    private static long nextPruneAt;
    private static long lastErrorLogAt;
    private static boolean connectedLogged;
    /** This start was written to the database (worker thread only). */
    private static boolean startMarked;

    // Server thread only.
    private static long nextHeartbeatAt, nextPollAt;
    /** The players of the other servers in the tab list: name, and the name of their server. */
    private static Map<String, String> remoteTab = Collections.emptyMap();
    private static Map<String, String> remoteTabNodes = Collections.emptyMap();
    private static Set<String> remoteOnlineNames = Collections.emptySet();
    private static int remoteCapacity;
    private static long remoteOnlineUpdated;

    /** Server-thread view; no SQL on the ping or tab path. Vanished players stay hidden. */
    public static int totalVisibleOnline() {
        return visibleProfiles().length;
    }

    public static com.mojang.authlib.GameProfile[] visibleProfiles() {
        Map<String, com.mojang.authlib.GameProfile> names = new java.util.TreeMap<>();
        if (running && System.currentTimeMillis() - remoteOnlineUpdated
            < Math.max(1, CointConfig.cluster.nodeTimeoutSeconds) * 1000L) {
            for (String name : remoteOnlineNames) names.put(
                name.toLowerCase(java.util.Locale.ROOT),
                new com.mojang.authlib.GameProfile(
                    java.util.UUID.nameUUIDFromBytes(
                        name.toLowerCase(java.util.Locale.ROOT)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    name));
        }
        MinecraftServer server = MinecraftServer.getServer();
        if (server != null && server.getConfigurationManager() != null) {
            for (Object object : server.getConfigurationManager().playerEntityList) {
                EntityPlayerMP player = (EntityPlayerMP) object;
                String name = player.getCommandSenderName()
                    .toLowerCase(java.util.Locale.ROOT);
                names.remove(name);
                if (!ServerUtils.isVanished(player)) names.put(name, player.getGameProfile());
            }
        }
        return names.values()
            .toArray(new com.mojang.authlib.GameProfile[0]);
    }

    public static int totalCapacity() {
        MinecraftServer server = MinecraftServer.getServer();
        int local = server == null ? 0 : server.getMaxPlayers();
        boolean fresh = running && System.currentTimeMillis() - remoteOnlineUpdated
            < Math.max(1, CointConfig.cluster.nodeTimeoutSeconds) * 1000L;
        return (int) Math.min(Integer.MAX_VALUE, (long) local + (fresh ? remoteCapacity : 0));
    }

    /** Their tab names (nickname, rank) as chat component JSON, where their server gave one. */
    private static Map<String, String> remoteDisplay = Collections.emptyMap();

    private ClusterService() {}

    /** A call on the cluster database, run on the worker thread. */
    interface DbCall<T> {

        T call(ClusterDatabase db) throws SQLException;
    }

    /**
     * Runs {@code call} on the worker, then {@code done} with its result on the server thread, or {@code failed} with
     * the error. False when the cluster is off: neither runs.
     */
    static <T> boolean query(DbCall<T> call, java.util.function.Consumer<T> done,
        java.util.function.Consumer<String> failed) {
        if (!running) {
            return false;
        }
        ClusterDatabase db = database;
        boolean queued = submit(() -> {
            try {
                T value = call.call(db);
                results.add(() -> done.accept(value));
            } catch (SQLException e) {
                logError("query", e);
                if (failed != null) {
                    results.add(() -> failed.accept(e.getMessage()));
                }
            } catch (RuntimeException | LinkageError e) {
                // Whatever went wrong, the caller hears of it: a query that never answers leaves it waiting for good.
                CointCore.LOG.error("[Cluster] Query failed", e);
                if (failed != null) {
                    results.add(() -> failed.accept(String.valueOf(e)));
                }
            }
        });
        if (!queued && failed != null) {
            results.add(() -> failed.accept("cluster stopping"));
        }
        return true;
    }

    /** The id of this server in the network. */
    public static String nodeId() {
        return nodeId;
    }

    public static String displayName() {
        return displayName;
    }

    public static boolean isRunning() {
        return running;
    }

    public static synchronized void start() {
        stopWorker();
        CointConfig.Cluster config = CointConfig.cluster;
        if (!config.enabled) {
            return;
        }
        nodeId = config.nodeId.trim();
        displayName = config.displayName.trim()
            .isEmpty() ? nodeId : config.displayName.trim();
        if (nodeId.isEmpty()) {
            CointCore.LOG.error("[Cluster] cluster.nodeId is empty: the cluster stays off");
            return;
        }
        database = new ClusterDatabase(config.jdbcUrl, config.username, config.password);
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "CointCore-Cluster");
            thread.setDaemon(true);
            return thread;
        });
        chatReadFrom = -1;
        shownChat.clear();
        startMarked = false;
        connectedLogged = false;
        nextHeartbeatAt = nextPollAt = 0;
        ClusterTpa.reset();
        ClusterCommands.reset();
        ClusterSanctions.reset();
        ClusterInventories.reset();
        ClusterPlayerResets.reset();
        running = true;
        CointCore.LOG.info("[Cluster] Starting as node '{}' ({})", nodeId, displayName);
    }

    /** Tells the others this server is going down, waiting a moment for it, and stops. */
    public static synchronized void stop() {
        ClusterEntryQueue.reset();
        if (!running) {
            return;
        }
        ClusterSessions.shutdown();
        running = false;
        ClusterDatabase db = database;
        String id = nodeId;
        worker.execute(() -> {
            try {
                db.stopped(id);
            } catch (SQLException e) {
                CointCore.LOG.warn("[Cluster] Could not mark this server stopped: {}", e.getMessage());
            }
        });
        stopWorker();
        clearRemoteTab();
        ClusterSanctions.reset();
        ClusterInventories.reset();
    }

    private static void stopWorker() {
        if (worker != null) {
            worker.shutdown();
            try {
                worker.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
            }
            worker.shutdownNow();
            worker = null;
        }
        if (database != null) {
            database.close();
            database = null;
        }
        results.clear();
        ClusterHub.reset();
        ClusterComfort.reset();
        ClusterPlayerResets.reset();
    }

    /** Global chat of a player here, for the other servers. */
    public static void publishPlayerChat(EntityPlayerMP sender, String senderFormatted, String text) {
        publishPlayerChat(sender, senderFormatted, text, false);
    }

    public static void publishPlayerChat(EntityPlayerMP sender, String senderFormatted, String text, boolean trade) {
        if (!running || !CointConfig.cluster.chatEnabled) {
            return;
        }
        // Read ranks here on the server thread, never after the worker or the receiving node picks this up.
        String senderEpoch = DiscordEpochFormatter.capture(sender);
        publish(
            trade ? "tradechat" : KIND_PLAYER,
            sender.getCommandSenderName(),
            senderFormatted,
            text,
            null,
            senderEpoch);
    }

    /** A Discord message this server received, for the other servers. */
    public static void publishAnnouncement(String text) {
        DiscordModerationWebhook.logAnnouncement(displayName(), text);
        if (running && CointConfig.cluster.chatEnabled) publish("announcement", "", "", text);
    }

    public static void publishItemLink(String sender, String formatted, String payload) {
        if (running && CointConfig.cluster.chatEnabled) publish("item_link", sender, formatted, payload);
    }

    /** Plain NEI link description for the Discord bridge; never rebroadcast as a second in-game message. */
    public static void publishItemNotice(String sender, String text) {
        publishItemNotice(sender, text, null);
    }

    public static void publishItemNotice(String sender, String text, String senderEpoch) {
        if (running && CointConfig.cluster.chatEnabled) publish("item_notice", sender, sender, text, null, senderEpoch);
    }

    public static void publishDiscordChat(String author, String text) {
        if (!running || !CointConfig.cluster.chatEnabled) {
            return;
        }
        publish(KIND_DISCORD, author, author, text);
    }

    /**
     * A private message for a player on another server. {@code senderDisplay}: the sender's name as shown. False when
     * the cluster or its chat is off.
     */
    public static boolean publishDirect(String sender, String senderDisplay, String target, String text) {
        if (!running || !CointConfig.cluster.chatEnabled) {
            return false;
        }
        publish(KIND_DM, sender, senderDisplay, text, target);
        return true;
    }

    /** A message of {@code kind} for one player on another server (tpa and its answer). */
    static boolean publishTo(String kind, String sender, String senderDisplay, String target, String text) {
        if (!running) {
            return false;
        }
        publish(kind, sender, senderDisplay, text, target);
        return true;
    }

    /** The name of a player online on another server, as that server spells it, or null. */
    public static String remotePlayerName(String name) {
        if (name == null || !running) {
            return null;
        }
        for (String remote : remoteTab.keySet()) {
            if (remote.equalsIgnoreCase(name)) {
                return remote;
            }
        }
        return null;
    }

    public static String remoteFormattedName(String name) {
        String json = remoteDisplay.get(name);
        if (json != null) try {
            // ClusterTabNames embeds legacy formatting in ChatComponentText. getUnformattedText preserves
            // those literal codes and exists on dedicated servers; getFormattedText is client-only in 1.7.10.
            return net.minecraft.util.IChatComponent.Serializer.func_150699_a(json)
                .getUnformattedText();
        } catch (RuntimeException ignored) { /* Unknown remote display: retain the authenticated username. */ }
        return name;
    }

    /** The display name of the server a player of another server is on, or null. */
    public static String remotePlayerServer(String name) {
        return remoteTab.get(name);
    }

    private static void publish(String kind, String sender, String senderFormatted, String text) {
        publish(kind, sender, senderFormatted, text, null);
    }

    private static void publish(String kind, String sender, String senderFormatted, String text, String target) {
        publish(kind, sender, senderFormatted, text, target, null);
    }

    private static void publish(String kind, String sender, String senderFormatted, String text, String target,
        String senderEpoch) {
        ClusterDatabase db = database;
        String id = nodeId;
        submit(() -> {
            try {
                db.publishChat(id, kind, sender, senderFormatted, text, target, senderEpoch);
            } catch (SQLException e) {
                logError("send chat", e);
            }
        });
    }

    /** The players of the other servers to show in the tab list: name, and the name of their server. */
    public static Map<String, String> remoteTab() {
        return remoteTab;
    }

    public static String remoteTabNode(String name) {
        return remoteTabNodes.getOrDefault(name, "");
    }

    public static String remoteTabDisplay(String name) {
        return remoteDisplay.get(name);
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Runnable result;
        while ((result = results.poll()) != null) {
            result.run();
        }
        if (!running) {
            return;
        }
        long now = System.currentTimeMillis();
        ClusterPlayerResets.tick(now);
        ClusterInventories.tick(now);
        CointConfig.Cluster config = CointConfig.cluster;
        if (now >= nextHeartbeatAt && heartbeatInFlight.compareAndSet(false, true)) {
            nextHeartbeatAt = now + config.heartbeatSeconds * 1000L;
            sendHeartbeat(config);
        }
        // Admission requests use the same transport and must work even with cross-server chat disabled.
        if (now >= nextPollAt && pollInFlight.compareAndSet(false, true)) {
            nextPollAt = now + config.chatPollMillis;
            pollChat();
        }
        ClusterSanctions.tick(now);
        ClusterTpa.prune();
        ClusterCommands.prune();
    }

    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.player instanceof EntityPlayerMP player) {
            ClusterSanctions.onLogin(player);
            ClusterWarnings.onLogin(player);
            ClusterTpa.onLogin(player);
            Map<String, String> names = new HashMap<>();
            for (String name : remoteTab.keySet()) {
                if (!name.equals(player.getCommandSenderName())) {
                    player.playerNetServerHandler.sendPacket(new S38PacketPlayerListItem(name, true, 0));
                    String display = remoteDisplay.get(name);
                    if (display != null) {
                        names.put(name, display);
                    }
                }
            }
            ClusterTabNames.send(names, player);
            ClusterCommands.onLogin(player);
        }
    }

    private static void sendHeartbeat(CointConfig.Cluster config) {
        MinecraftServer server = MinecraftServer.getServer();
        List<ClusterDatabase.PlayerRow> players = new ArrayList<>();
        for (Object o : server.getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) o;
            if (ServerUtils.isVanished(player)) {
                // Hidden here, so hidden from the other servers too: tab, /list, /seen, /msg and /tpa.
                continue;
            }
            players.add(row(player));
        }
        double tps = tps(server);
        ClusterDatabase db = database;
        String id = nodeId, name = displayName, address = config.address;
        int timeout = config.nodeTimeoutSeconds;
        int capacity = server.getMaxPlayers();
        boolean tab = config.tabEnabled;
        submit(() -> {
            try {
                db.heartbeat(id, name, address, tps, players, !startMarked);
                startMarked = true;
                List<ClusterDatabase.RemotePlayer> remote = db.remotePlayers(id, timeout);
                int otherCapacity = db.refreshCapacity(id, capacity, timeout);
                if (!connectedLogged) {
                    connectedLogged = true;
                    CointCore.LOG.info("[Cluster] Connected to the cluster database");
                }
                results.add(() -> {
                    Set<String> names = new java.util.HashSet<>();
                    for (ClusterDatabase.RemotePlayer player : remote) names.add(player.name);
                    remoteOnlineNames = names;
                    remoteCapacity = otherCapacity;
                    remoteOnlineUpdated = System.currentTimeMillis();
                    applyRemoteTab(tab ? remote : Collections.emptyList());
                });
            } catch (SQLException e) {
                logError("heartbeat", e);
                // Unknown who is where: better nobody than ghosts.
                results.add(() -> {
                    remoteOnlineNames = Collections.emptySet();
                    remoteCapacity = 0;
                    applyRemoteTab(Collections.emptyList());
                });
            } finally {
                heartbeatInFlight.set(false);
            }
        });
    }

    private static ClusterDatabase.PlayerRow row(EntityPlayerMP player) {
        return new ClusterDatabase.PlayerRow(
            player.getUniqueID()
                .toString(),
            player.getCommandSenderName(),
            ClusterTabNames.displayJson(player),
            player.dimension,
            player.posX,
            player.posY,
            player.posZ);
    }

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!running || !(event.player instanceof EntityPlayerMP player)) {
            return;
        }
        ClusterInventories.logout(player);
        if (ServerUtils.isVanished(player)) return;
        ClusterDatabase.PlayerRow row = row(player);
        ClusterDatabase db = database;
        String id = nodeId;
        submit(() -> {
            try {
                db.leftAt(id, row);
            } catch (SQLException e) {
                logError("last place", e);
            }
        });
    }

    private static void pollChat() {
        ClusterDatabase db = database;
        String id = nodeId;
        boolean inventoryReply = ClusterInventories.awaitingReply();
        submit(() -> {
            try {
                if (chatReadFrom < 0) {
                    // Started now: what was said before is not shown again.
                    chatReadFrom = chatFloor = db.lastChatId();
                }
                List<ClusterDatabase.ChatRow> rows = db
                    .chatSince(id, Math.max(0, chatReadFrom - CHAT_REREAD), CHAT_BATCH + CHAT_REREAD);
                List<ClusterDatabase.ChatRow> fresh = new ArrayList<>();
                for (ClusterDatabase.ChatRow row : rows) {
                    if (row.id <= chatFloor || !shownChat.add(row.id)) {
                        continue;
                    }
                    chatReadFrom = Math.max(chatReadFrom, row.id);
                    if (!row.own || ClusterSanctions.KIND_NOTICE.equals(row.kind)) {
                        fresh.add(row);
                    }
                }
                trimShown();
                if (!fresh.isEmpty()) {
                    results.add(() -> showChat(fresh));
                }
                InventoryStore.Batch inventories = InventoryStore.poll(db, id, inventoryReply);
                if (!inventories.requests()
                    .isEmpty()
                    || !inventories.replies()
                        .isEmpty()) {
                    results.add(() -> ClusterInventories.apply(inventories));
                }
                InventoryTransferStore.Batch transfers = InventoryTransferStore.poll(db, id);
                if (!transfers.jobs()
                    .isEmpty()
                    || !transfers.replies()
                        .isEmpty()) {
                    if (!transfers.replies()
                        .isEmpty()) InventoryTransferStore.notified(db, transfers.replies());
                    results.add(() -> InventoryTransfers.apply(transfers));
                }
                long now = System.currentTimeMillis();
                if (now >= nextPruneAt) {
                    nextPruneAt = now + PRUNE_EVERY_MS;
                    db.pruneChat(CHAT_KEEP_MINUTES);
                    InventoryStore.prune(db);
                    InventoryTransferStore.prune(db);
                }
            } catch (SQLException e) {
                logError("read chat", e);
            } finally {
                pollInFlight.set(false);
            }
        });
    }

    /** Runs on the worker; dropped when the cluster is stopping. */
    private static boolean submit(Runnable task) {
        ExecutorService w = worker;
        if (w == null) {
            heartbeatInFlight.set(false);
            pollInFlight.set(false);
            return false;
        }
        try {
            w.execute(task);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            heartbeatInFlight.set(false);
            pollInFlight.set(false);
            return false;
        }
    }

    private static void trimShown() {
        Iterator<Long> it = shownChat.iterator();
        while (shownChat.size() > 2000 && it.hasNext()) {
            it.next();
            it.remove();
        }
    }

    private static void showChat(List<ClusterDatabase.ChatRow> rows) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null) {
            return;
        }
        for (ClusterDatabase.ChatRow row : rows) {
            if (ClusterSanctions.KIND_NOTICE.equals(row.kind)) {
                ClusterSanctions.receiveNotice(row);
                continue;
            }
            if (ClusterEntryQueue.KIND.equals(row.kind)) {
                ClusterEntryQueue.onMessage(row);
                continue;
            }
            if (ClusterSpy.isMessage(row)) {
                ClusterSpy.receive(row);
                continue;
            }
            if (ClusterAdminChat.isMessage(row)) {
                ClusterAdminChat.receive(row);
                continue;
            }
            if (!CointConfig.cluster.chatEnabled) continue;
            if ("item_notice".equals(row.kind)) {
                DiscordModerationWebhook.logRemoteGlobal(row.nodeName, row.sender, row.text, row.senderEpoch);
                continue;
            }
            if ("announcement".equals(row.kind)) {
                server.getConfigurationManager()
                    .sendChatMsg(new ChatComponentText("§8[" + row.nodeName + "]§r " + row.text));
                DiscordModerationWebhook.logAnnouncement(row.nodeName, row.text);
                continue;
            }
            if ("item_link".equals(row.kind)) {
                ClusterItemLinks.receive(row.nodeName, row.senderFormatted, row.text);
                continue;
            }
            if (KIND_DM.equals(row.kind)) {
                DirectMessages.deliverRemote(row.sender, row.senderFormatted, row.nodeName, row.target, row.text);
                continue;
            }
            if (KIND_CRAFT.equals(row.kind)) {
                RemoteMe.deliverCraftNotice(row.nodeName, row.target, row.text);
                continue;
            }
            if (KIND_TPA.equals(row.kind) || KIND_TPA_OK.equals(row.kind)) {
                ClusterTpa.onMessage(row);
                continue;
            }
            if (ClusterCommands.isKind(row.kind)) {
                ClusterCommands.onMessage(row);
                continue;
            }
            if (ClusterTrades.isTradeKind(row.kind)) {
                ClusterTrades.onMessage(row);
                continue;
            }
            String name;
            if (KIND_DISCORD.equals(row.kind)) {
                name = "§9[Discord]§r " + row.sender;
            } else {
                name = row.senderFormatted;
                // Only players' chat goes to Discord: Discord's own messages came from there.
                DiscordModerationWebhook.logRemoteGlobal(
                    row.nodeName,
                    row.sender,
                    "tradechat".equals(row.kind) ? "[$] " + row.text : row.text,
                    row.senderEpoch);
            }
            boolean trade = "tradechat".equals(row.kind);
            ChatComponentText component = ChatUtil
                .getChatMessage(name, row.text, trade ? "$" : "G", KIND_DISCORD.equals(row.kind) ? null : row.nodeName);
            coint.chat.ChatChannels
                .broadcast(trade ? coint.chat.ChatChannel.TRADE : coint.chat.ChatChannel.GLOBAL, component);
            CointCore.LOG.info("[GLOBAL/{}] {}: {}", row.nodeName, row.sender, row.text);
        }
    }

    private static void applyRemoteTab(List<ClusterDatabase.RemotePlayer> players) {
        Map<String, String> next = new HashMap<>();
        Map<String, String> nextNodes = new HashMap<>();
        Map<String, String> nextDisplay = new HashMap<>();
        if (running) {
            for (ClusterDatabase.RemotePlayer player : players) {
                next.put(player.name, player.nodeName);
                nextNodes.put(player.name, player.nodeId);
                if (player.display != null) {
                    nextDisplay.put(player.name, player.display);
                }
            }
        }
        Map<String, String> previous = remoteTab;
        Map<String, String> previousDisplay = remoteDisplay;
        remoteTabNodes = Collections.unmodifiableMap(nextNodes);
        if (next.equals(previous) && nextDisplay.equals(previousDisplay)) {
            return;
        }
        MinecraftServer server = MinecraftServer.getServer();
        Set<String> localNames = new java.util.HashSet<>();
        for (Object o : server.getConfigurationManager().playerEntityList) {
            localNames.add(((EntityPlayerMP) o).getCommandSenderName());
        }
        for (String name : previous.keySet()) {
            // A player who has come here keeps the line of his own.
            if (!next.containsKey(name) && !localNames.contains(name)) {
                broadcast(new S38PacketPlayerListItem(name, false, 0));
            }
        }
        for (String name : next.keySet()) {
            if (!previous.containsKey(name) && !localNames.contains(name)) {
                broadcast(new S38PacketPlayerListItem(name, true, 0));
            }
        }
        remoteTab = Collections.unmodifiableMap(next);
        Map<String, String> changed = new HashMap<>();
        for (Map.Entry<String, String> e : nextDisplay.entrySet()) {
            String name = e.getKey();
            // A new line, or a new name on a line already shown.
            if (!localNames.contains(name) && (!previous.containsKey(name) || !e.getValue()
                .equals(previousDisplay.get(name)))) {
                changed.put(name, e.getValue());
            }
        }
        remoteDisplay = Collections.unmodifiableMap(nextDisplay);
        ClusterTabNames.send(changed, null);
    }

    private static void clearRemoteTab() {
        applyRemoteTab(Collections.emptyList());
        remoteTab = Collections.emptyMap();
        remoteTabNodes = Collections.emptyMap();
        remoteOnlineNames = Collections.emptySet();
        remoteOnlineUpdated = 0;
        remoteDisplay = Collections.emptyMap();
    }

    private static void broadcast(S38PacketPlayerListItem packet) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null) {
            return;
        }
        server.getConfigurationManager()
            .sendPacketToAllPlayers(packet);
    }

    private static double tps(MinecraftServer server) {
        long[] times = server.tickTimeArray;
        if (times == null || times.length == 0) {
            return 20;
        }
        long sum = 0;
        for (long time : times) {
            sum += time;
        }
        double ms = sum / (double) times.length / 1_000_000.0;
        return ms <= 50 ? 20 : 1000.0 / ms;
    }

    private static void logError(String what, SQLException e) {
        long now = System.currentTimeMillis();
        if (now - lastErrorLogAt >= ERROR_LOG_EVERY_MS) {
            lastErrorLogAt = now;
            CointCore.LOG.warn("[Cluster] Database error ({}): {}", what, e.getMessage());
        }
        connectedLogged = false;
        if (database != null) {
            database.close();
        }
    }
}
