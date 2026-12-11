package coint;

import net.minecraft.network.NetworkManager;

import com.gtnewhorizon.gtnhlib.config.ConfigException;

import coint.cluster.ClusterPolls;
import coint.cluster.InventoryNetwork;
import coint.cluster.PollNetwork;
import coint.commands.CmdRegistry;
import coint.commands.privilege.DsetNetwork;
import coint.commands.spy.DmLogger;
import coint.commands.temprank.TempRankManager;
import coint.commands.temprank.TempRankTask;
import coint.epochsync.EpochRegistry;
import coint.events.EventNei;
import coint.http.HubWebSocket;
import coint.integration.appliedenergistics2.LiteCraftingMode;
import coint.integration.discord.DiscordGlobalBridge;
import coint.integration.discord.DiscordModerationWebhook;
import coint.integration.discord.DiscordPunishmentWebhook;
import coint.integration.gregtechnightmare.GTNRecipes;
import coint.integration.personalspace.PDimRewardSyncEvents;
import coint.integration.personalspace.PersonalSpaceTeamReward;
import coint.integration.serverutilities.RanksManager;
import coint.network.PacketOpenWorlds;
import coint.network.WorldTravelNetwork;
import coint.player.PlayerResetEvents;
import coint.restart.RestartManager;
import coint.util.PermissionsUtil;
import coint.worldtravel.WorldTravelManager;
import coint.worldtravel.WorldTravelServerEvents;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerAboutToStartEvent;
import cpw.mods.fml.common.event.FMLServerStartedEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppedEvent;
import serverutils.ServerUtilitiesConfig;
import serverutils.lib.data.Universe;

/**
 * Common proxy for both client and server.
 */
public class CommonProxy {

    /**
     * Called during FML preInit phase
     */
    @SuppressWarnings("unused")
    public void preInit(FMLPreInitializationEvent event) {
        try {
            CointConfig.load();
        } catch (ConfigException e) {
            throw new RuntimeException(e);
        }
        coint.migration.MigrationGuard.load();

        coint.cluster.ClusterAccess.configure(
            CointConfig.cluster.accessAuthorityNodeId,
            CointConfig.cluster.accessPollSeconds,
            CointConfig.cluster.accessSyncOperators);

        WorldTravelNetwork.init();
        coint.chat.AdminChat.initNetwork();
        EventNei.initNetwork();
        LiteCraftingMode.initNetwork();
        PollNetwork.init();
        InventoryNetwork.init();
        DsetNetwork.init();
        coint.cluster.TeamHistoryNetwork.init();
        coint.migration.MigrationNetwork.init();
        coint.supply.SupplyBlocks.register();
        coint.cards.CardBlocks.register();
        if (event.getSide()
            .isServer()) {
            WorldTravelManager.init(event.getModConfigurationDirectory());
        }

        CointCore.LOG.info("CointCore GTNH version {} initializing...", Tags.VERSION);
    }

    /**
     * Called during FML init phase
     */
    @SuppressWarnings("unused")
    public void init(FMLInitializationEvent event) {
        PermissionsUtil.register();
        cpw.mods.fml.common.network.NetworkRegistry.INSTANCE
            .registerGuiHandler(CointCore.instance, new coint.supply.SupplyGuiHandler());
        if (event.getSide()
            .isServer()) {
            FMLCommonHandler.instance()
                .bus()
                .register(WorldTravelServerEvents.INSTANCE);
            FMLCommonHandler.instance()
                .bus()
                .register(PDimRewardSyncEvents.INSTANCE);
            FMLCommonHandler.instance()
                .bus()
                .register(RestartManager.INSTANCE);
            FMLCommonHandler.instance()
                .bus()
                .register(PlayerResetEvents.INSTANCE);
        }
    }

    /**
     * Called during FML postInit phase
     */
    public void queueWorldTravelGui(PacketOpenWorlds packet) {}

    public void receiveChatChannel(coint.chat.PacketChatChannel packet) {}

    public void receiveAdminChatAccess(boolean allowed) {}

    public void receiveEventNei(NetworkManager connection, boolean hidden) {}

    public void receiveLiteCraftingPrompt(NetworkManager connection, LiteCraftingMode.Prompt prompt) {}

    public void receivePoll(NetworkManager connection, PollNetwork.Prompt prompt) {}

    public void receivePollReply(NetworkManager connection, PollNetwork.Reply reply) {}

    public void receiveInventory(NetworkManager connection, InventoryNetwork.Update update) {}

    public void receiveDset(NetworkManager connection, DsetNetwork.Update update) {}

    public void receiveOwnInventory(NetworkManager connection, InventoryNetwork.OwnUpdate update) {}

    public void receiveTeamHistory(coint.cluster.PacketTeamHistory packet) {}

    public void setPDimRewardBlockedClient(boolean blocked) {}

    public boolean isPDimRewardBlockedClient() {
        return false;
    }

    public void postInit(FMLPostInitializationEvent event) {
        GTNRecipes.init();
    }

    public void serverAboutToStart(FMLServerAboutToStartEvent event) {
        DiscordPunishmentWebhook.reload(event.getServer());
        EpochRegistry.init(event);
        DmLogger.init(new java.io.File("."));
        CointCore.LOG.info("CointCore GTNH initialized successfully");
    }

    /**
     * Called when server is starting
     */
    public void serverStarting(FMLServerStartingEvent event) {
        coint.migration.MigrationMove.reset();
        coint.cluster.TeamHistory.reset();
        coint.cluster.ClusterAccess.configure(
            CointConfig.cluster.accessAuthorityNodeId,
            CointConfig.cluster.accessPollSeconds,
            CointConfig.cluster.accessSyncOperators);
        coint.cluster.MigrationCoordinator
            .configure(CointConfig.cluster.migrationEnabled, CointConfig.cluster.migrationSharedDirectory);
        CmdRegistry.register(event);
    }

    @SuppressWarnings("unused")
    public void serverStarted(FMLServerStartedEvent event) {
        DiscordGlobalBridge.start();
        coint.cluster.ClusterService.start();
        coint.blocklog.BlockLog.start();
        coint.integration.discord.DiscordDropLog.start();
        coint.supply.SupplyJournal.replay();
        if (CointConfig.api.wsEnabled) {
            HubWebSocket.get();
        }
        if (!ServerUtilitiesConfig.tasks.cleanup.enabled) {
            Universe universe = Universe.get();
            universe.scheduleTask(new CleanupTask(), CointConfig.general.cleanupEnabled);
        }
        // Register epoch ranks into ServerUtilities now that both EpochRegistry and
        // Ranks.INSTANCE are guaranteed to be fully initialized.
        RanksManager.get()
            .updateRanks();

        PersonalSpaceTeamReward.onServerStarted();

        // Restore active temp-rank assignments and start the expiry checker.
        if (Loader.isModLoaded("serverutilities")) {
            TempRankManager.reset(); // discard stale state from a previous session in this JVM
            TempRankManager.get()
                .restoreAll();
            Universe.get()
                .scheduleTask(new TempRankTask());
        }
        coint.cluster.ClusterAccess.start();
    }

    @SuppressWarnings("unused")
    public void serverStopped(FMLServerStoppedEvent event) {
        coint.chat.ChatChannels.reset();
        EventNei.reset();
        LiteCraftingMode.reset();
        coint.migration.MigrationStorage.stop();
        coint.cluster.ClusterAccess.reset();
        coint.cluster.ClusterService.stop();
        ClusterPolls.reset();
        coint.cluster.TeamHistory.reset();
        coint.blocklog.BlockLog.stop();
        coint.integration.discord.DiscordDropLog.stop();
        coint.blocklog.CommandBlockLog.reset();
        coint.chunkbonus.ChunkBonus.reset();
        coint.cards.CardTables.clear();
        coint.trade.TradeManager.clear();
        coint.supply.SupplyJournal.reset();
        RestartManager.INSTANCE.reset();
        PlayerResetEvents.INSTANCE.reset();
        DmLogger.close();
        DiscordGlobalBridge.shutdown();
        DiscordModerationWebhook.shutdown();
        DiscordPunishmentWebhook.shutdown();
        if (CointConfig.api.wsEnabled) {
            HubWebSocket.get()
                .closeNormal("Перезагрузка");
        }
    }
}
