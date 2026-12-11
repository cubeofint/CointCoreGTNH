package coint;

import java.net.URI;
import java.net.URISyntaxException;

import com.gtnewhorizon.gtnhlib.config.Config;
import com.gtnewhorizon.gtnhlib.config.ConfigException;
import com.gtnewhorizon.gtnhlib.config.ConfigurationManager;

/**
 * Configuration handler for CointCore.
 */
@Config(modid = CointCore.MOD_ID, category = "", configSubDirectory = "../cointcore/")
public class CointConfig {

    public static final String RELOAD = "reload";

    public static void load() throws ConfigException {
        ConfigurationManager.registerConfig(CointConfig.class);
    }

    public static void reload() {
        ConfigurationManager.reloadConfig(CointConfig.class, RELOAD);
    }

    public static final General general = new General();
    public static final Epochs epochs = new Epochs();
    public static final Api api = new Api();
    public static final MobLimiter limiter = new MobLimiter();
    public static final Chat chat = new Chat();
    public static final Discord discord = new Discord();
    public static final Cleaner cleaner = new Cleaner();
    public static final ArcaneBore arcaneBore = new ArcaneBore();
    public static final Infusion infusion = new Infusion();
    public static final Conduits conduits = new Conduits();
    public static final Crops crops = new Crops();
    public static final Restart restart = new Restart();
    public static final Cluster cluster = new Cluster();
    public static final Trade trade = new Trade();
    public static final BlockLog blockLog = new BlockLog();
    public static final DropLog dropLog = new DropLog();
    public static final Building building = new Building();

    public static class Building {

        @Config.Ignore
        public static final int MAX_SELECTED_BLOCKS = 100_000;

        @Config.Comment("Maximum cuboid volume for //dset. Only the player's own base/claims and building blocks are allowed.")
        @Config.DefaultInt(MAX_SELECTED_BLOCKS)
        @Config.RangeInt(min = 1, max = MAX_SELECTED_BLOCKS)
        @Config.Reloadable(RELOAD)
        public int maxBlocks;

        @Config.Comment("Maximum //dset positions checked or changed per server tick, across all players.")
        @Config.DefaultInt(256)
        @Config.RangeInt(min = 1, max = 4096)
        @Config.Reloadable(RELOAD)
        public int blocksPerTick;

        @Config.Comment("Additional registry names for //dset. Decorative concrete, Ztones and Chisel are recognized automatically. Resource blocks, tile entities and liquids are excluded even when listed here.")
        @Config.DefaultStringList({})
        @Config.Reloadable(RELOAD)
        public String[] extraBlocks;
    }

    public static class General {

        @Config.Comment("Is GTNH version 2.9+")
        @Config.DefaultBoolean(false)
        public boolean isNew;

        @Config.Comment("Client, AMD cards only: keep GL_FRAMEBUFFER_SRGB off each frame (fixes colors too bright when sRGB is applied twice)")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean amdSrgbFix;

        @Config.Comment("Client: register /bptest, which opens the look-only battle pass prototype. Needs a restart")
        @Config.DefaultBoolean(false)
        public boolean battlePassPreview;

        @Config.Comment("Enable entity cleanup")
        @Config.DefaultBoolean(true)
        public boolean cleanupEnabled;

        @Config.Comment("Enable pdim 'out of world' death saver")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean pdimSaverEnabled;

        @Config.Comment("Enable iTNT|nuke explosion")
        @Config.DefaultBoolean(false)
        @Config.Reloadable(RELOAD)
        public boolean ic2ExplosionEnabled;

        @Config.Comment("Unload empty non-critical dimensions (no players, no forced chunks) after server start")
        @Config.DefaultBoolean(true)
        public boolean unloadEmptyDimensions;

        @Config.Comment("Log imports taking over 3 seconds, including bus coordinates and network call counters. Diagnostic only; does not limit machine work.")
        @Config.DefaultBoolean(true)
        public boolean aeImportDiagnostics;

        @Config.Comment("Prevent IC2 water kinetic generators from synchronously loading chunks while checking rotor space")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean preventIc2WaterKineticChunkLoading;

        @Config.Comment("Prevent Magic Bees apiaries from synchronously loading chunks while searching for aura providers")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean preventMagicApiaryChunkLoading;

        @Config.Comment("Number of player slots reserved for ranks with cointcore.reserved_slot permission")
        @Config.DefaultInt(5)
        @Config.RangeInt(min = 0, max = 1000)
        @Config.Reloadable(RELOAD)
        public int reservedSlots;

        @Config.Comment("Radius in chunks around each player for random block ticks (crop growth, grass, leaves, snow, "
            + "lightning). Chunks further away but within view-distance are still sent and their tile entities and "
            + "entities still tick. Chunk-loaded chunks always tick. 0 = use server view-distance (vanilla)")
        @Config.DefaultInt(0)
        @Config.RangeInt(min = 0, max = 32)
        @Config.Reloadable(RELOAD)
        public int randomTickChunkRadius;

    }

    public static class ArcaneBore {

        @Config.Comment("Enable idle sleep optimization for Thaumcraft Arcane Bores")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean enabled;

        @Config.Comment("Seconds without a dig target before a powered Arcane Bore enters sleep mode")
        @Config.DefaultInt(300)
        @Config.RangeInt(min = 1, max = 86400)
        @Config.Reloadable(RELOAD)
        public int idleTimeoutSeconds;

        @Config.Comment("How often a sleeping Arcane Bore runs one normal server tick to look for work")
        @Config.DefaultInt(20)
        @Config.RangeInt(min = 1, max = 1200)
        @Config.Reloadable(RELOAD)
        public int sleepCheckIntervalTicks;

        @Config.Comment("Prevent Arcane Bore scans from synchronously loading unloaded chunks")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean preventChunkLoading;
    }

    public static class Infusion {

        @Config.Comment("Replace the infusion altar block scan with a loaded-tile search, and skip repeat scans during an active craft")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean fastSurroundings;

        @Config.Comment("Minimum ticks between infusion surroundings scans while crafting. Starting a craft always scans immediately")
        @Config.DefaultInt(80)
        @Config.RangeInt(min = 1, max = 1200)
        @Config.Reloadable(RELOAD)
        public int surroundingsIntervalTicks;

        @Config.Comment("Find essentia sources from tile entities in already loaded chunks. Jars in unloaded chunks are ignored instead of loading those chunks")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean fastEssentiaSearch;
    }

    public static class Conduits {

        @Config.Comment("Coalesce EnderIO redstone conduit network rebuilds. The first change still rebuilds immediately; later changes within the interval share one rebuild. Interval 1 disables coalescing")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean redstoneRebuildThrottle;

        @Config.Comment("Minimum ticks between redstone conduit network rebuilds after a neighbor block change")
        @Config.DefaultInt(5)
        @Config.RangeInt(min = 1, max = 200)
        @Config.Reloadable(RELOAD)
        public int redstoneRebuildIntervalTicks;
    }

    public static class Crops {

        @Config.Comment("Spread CropsNH growth ticks by crop position so a whole field does not grow on the same server tick")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean spreadGrowthTicks;
    }

    public static class Restart {

        @Config.Comment("Enable safe automatic restarts through CointCore")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean autoEnabled;

        @Config.Comment("Automatic restart times in server local time. Use HH:mm; midnight is 00:00")
        @Config.DefaultStringList({ "00:00", "06:00", "12:00", "18:00" })
        @Config.Reloadable(RELOAD)
        public String[] autoTimes;

        @Config.Comment("Show time remaining until the next restart in the ServerUtilities TAB footer")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean showInTab;
    }

    public static class Cleaner {

        @Config.Comment("Enable personal dimensions cleaner")
        @Config.DefaultBoolean(true)
        public boolean enabled;

        @Config.Comment("Enable personal dimensions freeze")
        @Config.DefaultBoolean(true)
        public boolean freezeEnabled;

        @Config.Comment("Enable personal dimensions delete")
        @Config.DefaultBoolean(false)
        public boolean deleteEnabled;

        @Config.Comment("[W.I.P] Remove player files with their dimension")
        @Config.DefaultBoolean(false)
        public boolean removePlayers;

        @Config.Comment("Number of days before dimension freeze due to team inactivity")
        @Config.DefaultInt(30)
        public int daysToFreeze;

        @Config.Comment("Number of days before dimension delete due to team inactivity")
        @Config.DefaultInt(180)
        public int daysToDelete;
    }

    public static class Epochs {

        @Config.Comment("Enable epoch synchronization module")
        @Config.DefaultBoolean(true)
        public boolean enabled;

        @Config.Comment("Automatically sync rank when a quest is completed")
        @Config.DefaultBoolean(true)
        public boolean syncOnQuestComplete;

        @Config.Comment("Sync ranks to all party members when a quest is completed")
        @Config.DefaultBoolean(true)
        public boolean partySync;

        @Config.Comment("Sync ranks to new players when they join a party")
        @Config.DefaultBoolean(true)
        public boolean syncNewPartyMembers;
    }

    @Config.Comment("only for local web api")
    public static class Api {

        @Config.Comment("[WIP] Enable sending player epoch updates")
        @Config.DefaultBoolean(false)
        public boolean notifyEnabled;

        @Config.Comment("Enable websocket")
        @Config.DefaultBoolean(false)
        public boolean wsEnabled;

        @Config.Comment("API host")
        @Config.DefaultString("localhost:5665")
        public String host;

        @Config.Comment("Server Tag in chat")
        @Config.DefaultString("S")
        @Config.Reloadable(RELOAD)
        public String serverTag;

        public URI getChatWs() throws URISyntaxException {
            return new URI("ws://" + host + "/ws/gtnh");
        }

        public URI buildUri(String ep) throws URISyntaxException {
            return new URI("http://" + host + "/gtnh" + ep);
        }
    }

    public static class MobLimiter {

        @Config.Comment("Enable mob limiter")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean enabled;

        @Config.Comment("Radius (in blocks) around the spawn point to count mobs in")
        @Config.DefaultInt(8)
        @Config.RangeInt(min = 8, max = 128)
        @Config.Reloadable(RELOAD)
        public int radius;

        @Config.Comment("General mobs cup within double the radius")
        @Config.DefaultInt(10)
        @Config.RangeInt(min = 0, max = 100)
        @Config.Reloadable(RELOAD)
        public int totalCup;

        @Config.Comment("Passive mobs cup within the radius")
        @Config.DefaultInt(3)
        @Config.RangeInt(min = 0, max = 50)
        @Config.Reloadable(RELOAD)
        public int passiveCup;

        @Config.Comment("Hostile mobs cup within the radius")
        @Config.DefaultInt(3)
        @Config.RangeInt(min = 0, max = 50)
        @Config.Reloadable(RELOAD)
        public int hostileCup;

        @Config.Comment("Run natural mob spawn scans once every N world ticks. 1 = vanilla")
        @Config.DefaultInt(2)
        @Config.RangeInt(min = 1, max = 20)
        @Config.Reloadable(RELOAD)
        public int spawnCheckInterval;

        @Config.Comment("Natural mob spawn cap as a percentage of vanilla")
        @Config.DefaultInt(75)
        @Config.RangeInt(min = 0, max = 100)
        @Config.Reloadable(RELOAD)
        public int naturalSpawnCapPercent;

        @Config.Comment("Throttle full hostile mob AI ticks when no player is nearby")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean aiThrottleEnabled;

        @Config.Comment("Hostile mobs within this distance of a player keep full-speed AI")
        @Config.DefaultInt(64)
        @Config.RangeInt(min = 16, max = 256)
        @Config.Reloadable(RELOAD)
        public int aiFullSpeedDistance;

        @Config.Comment("Run full AI once every N ticks for hostile mobs farther than aiFullSpeedDistance. 1 = vanilla")
        @Config.DefaultInt(2)
        @Config.RangeInt(min = 1, max = 20)
        @Config.Reloadable(RELOAD)
        public int aiThrottleInterval;

        @Config.Comment("Skip Forge LivingUpdateEvent on throttled far-entity ticks")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean livingUpdateThrottleEnabled;

        @Config.Comment("Prevent vanilla chest adjacency checks from synchronously loading neighboring chunks")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean preventChestChunkLoading;

        @Config.Comment("Make the vanilla per-dimension natural spawn cap static, ignoring player spread")
        @Config.DefaultBoolean(false)
        @Config.Reloadable(RELOAD)
        public boolean staticVanillaCap;

    }

    public static class Discord {

        @Config.Comment("Enable Discord chat bridge")
        @Config.DefaultBoolean(false)
        @Config.Reloadable(RELOAD)
        public boolean enabled;

        @Config.Comment("Discord bot token. Do not share it")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String botToken;

        @Config.Comment("Main Discord chat channel ID for LOCAL/GLOBAL and Discord -> Minecraft GLOBAL")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String channelId;

        @Config.Comment("Legacy main Discord chat channel ID fallback")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String globalChannelId;

        @Config.Comment("Discord channel ID for private-message log")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String logChannelId;

        @Config.Comment("Discord webhook URL for new player bans and mutes. Keep private; empty disables sending")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String punishmentWebhookUrl;

        @Config.Comment("Send global Minecraft chat to the main Discord channel")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean sendGlobalChat;

        @Config.Comment("Send local Minecraft chat to the main Discord channel")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean sendLocalChat;

        @Config.Comment("Send private Minecraft messages to the private-message Discord channel")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean sendPrivateChat;

        @Config.Comment("Discord -> Minecraft poll interval in seconds")
        @Config.DefaultInt(2)
        @Config.RangeInt(min = 1, max = 30)
        @Config.Reloadable(RELOAD)
        public int pollIntervalSeconds;

        @Config.Comment("Discord channel ID for the pinned server-status message. Empty = use the main Discord chat channel")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String statusChannelId;

        @Config.Comment("Server name shown in the Discord status message. Empty = derive it from api.serverTag")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String statusServerName;

        @Config.Comment("Server-status message update interval in seconds")
        @Config.DefaultInt(10)
        @Config.RangeInt(min = 5, max = 300)
        @Config.Reloadable(RELOAD)
        public int statusUpdateSeconds;

        @Config.Comment("Send Discord messages when this server starts and stops")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean announceServerLifecycle;
    }

    // TODO: move to client mod
    public static class Chat {

        @Config.Comment("Show channel tabs in the chat screen (all, local, global, trade, private, authorized admin)")
        @Config.DefaultBoolean(true)
        public boolean tabsEnabled;

        @Config.Comment("Enable permission-restricted admin chat (/adminchat), shared across cluster nodes")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean adminChatEnabled;

        @Config.Comment("Cooldown between $ trade chat messages in seconds (0 disables)")
        @Config.DefaultInt(10)
        @Config.RangeInt(min = 0, max = 3600)
        @Config.Reloadable(RELOAD)
        public int tradeCooldownSeconds;

        @Config.Comment("Enable chat splitting")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean splitEnabled;

        @Config.Comment("Radius of local chat")
        @Config.DefaultInt(300)
        @Config.RangeInt(min = 50, max = 10000)
        @Config.Reloadable(RELOAD)
        public int radius;

        @Config.Comment("Prefix for global chat")
        @Config.DefaultString("!")
        @Config.Reloadable(RELOAD)
        public String prefix;

        @Config.Comment("Formatting of chat message. Required params: {name}, {msg}. Optional: {time}, {origin}, {origin_sep}|{sep_origin} (with separator)")
        @Config.DefaultString("§7[{time}][{origin}]§r {name}: {msg}")
        @Config.Reloadable(RELOAD)
        public String msgFormat;

        @Config.Comment("Enable login message. Works only if NewHorizonsCoreMod login msg disabled.")
        @Config.DefaultBoolean(true)
        public boolean loginMsgEnabled;

        @Config.Comment("Login message lines")
        @Config.DefaultStringList({ "&6&m————————————————————————————————————————————",
            "&fWelcome to our server, %player%!", "&7Configure these lines in cointcore.cfg -> [login_message]" })
        public String[] loginMessageLines;
    }

    public static class Cluster {

        @Config.Comment("Link this server with the other servers of the network through a shared MySQL database "
            + "(cross-server chat, shared tab list)")
        @Config.DefaultBoolean(false)
        public boolean enabled;

        @Config.Comment("Unique id of this server in the network, e.g. main, endgame, hub")
        @Config.DefaultString("main")
        public String nodeId;

        @Config.Comment("Name of this server shown to players on the other servers (chat, tab list)")
        @Config.DefaultString("Main")
        public String displayName;

        @Config.Comment("host:port players are sent to when they move to this server. Several routes separated by "
            + "commas (e.g. a direct one and one through a proxy): each player takes the one on the host he is "
            + "connected through now, else the first")
        @Config.DefaultString("127.0.0.1:25565")
        public String address;

        @Config.Comment("JDBC url of the shared cluster database")
        @Config.DefaultString("jdbc:mysql://127.0.0.1:3306/coint_cluster")
        public String jdbcUrl;

        @Config.Comment("Database user")
        @Config.DefaultString("coint")
        public String username;

        @Config.Comment("Database password. Do not share it")
        @Config.DefaultString("")
        public String password;

        @Config.Comment("How often this server reports itself and its players to the database (seconds)")
        @Config.DefaultInt(5)
        @Config.RangeInt(min = 1, max = 60)
        public int heartbeatSeconds;

        @Config.Comment("A server not heard from for this long is treated as offline (seconds)")
        @Config.DefaultInt(30)
        @Config.RangeInt(min = 5, max = 600)
        public int nodeTimeoutSeconds;

        @Config.Comment("How often new chat messages from the other servers are fetched (milliseconds)")
        @Config.DefaultInt(500)
        @Config.RangeInt(min = 100, max = 10000)
        public int chatPollMillis;

        @Config.Comment("Share global chat with the other servers. Discord relay runs only on servers with discord.enabled: "
            + "enable Discord on one server only, it relays the chat of all servers")
        @Config.DefaultBoolean(true)
        public boolean chatEnabled;

        @Config.Comment("Show players of the other servers in the tab list")
        @Config.DefaultBoolean(true)
        public boolean tabEnabled;

        @Config.Comment("A player who has no home server yet gets this one as home when he joins. "
            + "Enable on the main server only: on the others such players stay guests")
        @Config.DefaultBoolean(true)
        public boolean assignHomeOnFirstJoin;

        @Config.Comment("Commands a guest (a player whose home is another server) may use here")
        @Config.DefaultStringList({ "server", "spawn", "msg", "tell", "w", "r", "list", "help", "tpa", "tpaccept",
            "tpdeny", "warp", "warps" })
        public String[] guestCommands;

        @Config.Comment("Seconds a player has to leave on his own after /server before he is disconnected with the address")
        @Config.DefaultInt(10)
        @Config.RangeInt(min = 3, max = 60)
        public int transferTimeoutSeconds;

        @Config.Comment("Id of the hub server, the same on every server of the network. Before a restart the players "
            + "wait there and are told when their server is up again (they go back with /server). Empty: no hub, restarts disconnect everyone. "
            + "Give the hub restart times of its own (restart.autoTimes): it can't take players while it restarts itself")
        @Config.DefaultString("")
        public String hubNodeId;

        @Config.Comment("Hub: seconds a restarted server runs before the players waiting for it are told it is up")
        @Config.DefaultInt(20)
        @Config.RangeInt(min = 0, max = 600)
        public int hubReturnDelaySeconds;

        @Config.Comment("Share bans, IP bans, mutes and warning history with the other servers. "
            + "New player bans, mutes and warnings are announced on every node.")
        @Config.DefaultBoolean(true)
        public boolean sanctionsEnabled;

        @Config.Comment("How often bans and mutes from the other servers are fetched (seconds)")
        @Config.DefaultInt(5)
        @Config.RangeInt(min = 1, max = 300)
        public int sanctionsPollSeconds;

        @Config.Comment("Remote ME terminal: a wireless terminal linked to an access point on another server of the "
            + "network opens that ME network here (look, take, put) instead of saying the station can't be found")
        @Config.DefaultBoolean(true)
        public boolean remoteMeEnabled;

        @Config.Comment("Remote ME terminal: show the remote network in AE2's own terminal window (sorting, search modes, NEI). "
            + "Off: a simpler window of our own. A terminal worn as a bauble always uses ours")
        @Config.DefaultBoolean(true)
        public boolean remoteMeNativeWindow;

        @Config.Comment("Hub and guests: flight, no damage, night vision, full hunger, and mobs leave them alone. "
            + "Guests are players whose home is another server; on the hub it is everyone")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean guestBuffs;

        @Config.Comment("Hub: how far from the world spawn players may go before they are put back on it (blocks, 0 = no limit). "
            + "Players with cointcore.cluster.hub_bypass are not held")
        @Config.DefaultInt(64)
        @Config.RangeInt(min = 0, max = 100000)
        @Config.Reloadable(RELOAD)
        public int hubRadius;

        @Config.Comment("Hub: a player who joins the hub from the launcher goes on to his home server when it is up. "
            + "A player with no home yet goes to this server (id); empty = he stays and picks one himself")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String newPlayerNodeId;

        @Config.Comment("Home node id after a completed full /playerreset. Use the same value on every node; never the hub.")
        @Config.DefaultString("alpha")
        public String playerResetHomeNodeId;

        @Config.Comment("Hub: send players who join from the launcher on to their home server when it is up")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean hubSendsHome;

        @Config.Comment("Node that owns the shared ServerUtilities ranks, player permissions and optional OP list. "
            + "Use the same node id on every server. Empty disables access synchronization. Edit global ranks on that node.")
        @Config.DefaultString("")
        public String accessAuthorityNodeId;

        @Config.Comment("Seconds between shared rank/permission checks")
        @Config.DefaultInt(5)
        @Config.RangeInt(min = 1, max = 300)
        public int accessPollSeconds;

        @Config.Comment("Also synchronize the authoritative node's OP list. Enable on the authority and followers "
            + "only when their OP lists should be identical")
        @Config.DefaultBoolean(false)
        public boolean accessSyncOperators;

        @Config.Comment("Directory containing migration ZIP archives, shared by all participating nodes. "
            + "Use the same absolute path on one host, or a shared filesystem mount across hosts. "
            + "Temporary data and replacement backups stay in each server's local migrations directory.")
        @Config.DefaultString("migrations")
        public String migrationSharedDirectory;

        @Config.Comment("Enable the admin migration handoff queue between nodes using the shared archive directory")
        @Config.DefaultBoolean(false)
        public boolean migrationEnabled;

        @Config.Comment("BetterQuesting quest UUID that requests team migration with online members' consent. Empty disables the trigger.")
        @Config.DefaultString("")
        public String migrationQuestId;

        @Config.Comment("Only this node handles the migration quest completion")
        @Config.DefaultString("alpha")
        public String migrationQuestSourceNode;

        @Config.Comment("Destination for the migration quest consent request")
        @Config.DefaultString("endgame")
        public String migrationQuestTargetNode;
    }

    public static class Trade {

        @Config.Comment("Player trade: /trade <nick>")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean enabled;

        @Config.Comment("How long a trade request waits for an answer, in seconds")
        @Config.DefaultInt(60)
        @Config.RangeInt(min = 10, max = 300)
        @Config.Reloadable(RELOAD)
        public int requestSeconds;

        @Config.Comment("Discord channel ID for the trade log. Empty = trades are logged only to logs/trades.log")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String discordChannelId;

        @Config.Comment("Items a player may receive in a trade only from an epoch on, one per line: "
            + "<epoch rank name>|<item>. Item: modid:name, modid:name@meta, modid:* (whole mod), "
            + "modid:prefix* (wildcard), ore:oreDictName. "
            + "E.g. \"epoch_hv|gregtech:gt.metaitem.01@32702\" or \"epoch_iv|ore:circuitElite\"")
        @Config.DefaultStringList({})
        @Config.Reloadable(RELOAD)
        public String[] epochItems;
    }

    public static class DropLog {

        @Config.Comment("Send player item drops and their pickups to a separate Discord webhook")
        @Config.DefaultBoolean(false)
        @Config.Reloadable(RELOAD)
        public boolean enabled;

        @Config.Comment("Discord webhook URL for the drop/pickup log. Keep private; empty disables sending")
        @Config.DefaultString("")
        @Config.Reloadable(RELOAD)
        public String webhookUrl;

        @Config.Comment("Display name used by the drop log webhook")
        @Config.DefaultString("GTNH Drop Log")
        @Config.Reloadable(RELOAD)
        public String webhookName;

        @Config.Comment("Ignore items: mod:item, mod:item:meta, @modid, or #oreDictionaryName")
        @Config.DefaultStringList({})
        @Config.Reloadable(RELOAD)
        public String[] ignoredItems;
    }

    public static class BlockLog {

        @Config.Comment("Log who broke and placed blocks, what explosions destroyed and what players took from and put "
            + "into containers. Kept in the cluster database (cluster.jdbcUrl, username, password), also when the "
            + "cluster itself is off. Admins look it up with /blocklog")
        @Config.DefaultBoolean(false)
        public boolean enabled;

        @Config.Comment("Log what players take from and put into containers (chests, machines, drawers...)")
        @Config.DefaultBoolean(true)
        @Config.Reloadable(RELOAD)
        public boolean containers;

        @Config.Comment("Days the records are kept")
        @Config.DefaultInt(30)
        @Config.RangeInt(min = 1, max = 365)
        @Config.Reloadable(RELOAD)
        public int retentionDays;
    }

}
