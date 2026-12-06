package coint;

import net.minecraft.network.NetworkManager;
import net.minecraftforge.common.MinecraftForge;

import coint.client.ClientEventNei;
import coint.client.ClientRestartOverlay;
import coint.client.ClientTransfer;
import coint.client.ClientWorldTravelEvents;
import coint.client.ClientWorldTravelState;
import coint.client.GuiClusterInventory;
import coint.client.GuiDset;
import coint.client.GuiLiteCraftingConfirm;
import coint.client.GuiPoll;
import coint.client.LogisticsPipesNotice;
import coint.client.SrgbGuard;
import coint.client.battlepass.CommandBattlePassPreview;
import coint.cluster.InventoryNetwork;
import coint.cluster.PollNetwork;
import coint.commands.privilege.DsetNetwork;
import coint.integration.appliedenergistics2.LiteCraftingMode;
import coint.network.PacketOpenWorlds;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.event.FMLInitializationEvent;

public class ClientProxy extends CommonProxy {

    private volatile boolean pdimRewardBlocked;

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        coint.client.spotify.ClientSpotify.init();
        coint.client.CommandKitManifest kitManifest = new coint.client.CommandKitManifest();
        net.minecraftforge.client.ClientCommandHandler.instance.registerCommand(kitManifest);
        FMLCommonHandler.instance()
            .bus()
            .register(kitManifest);
        FMLCommonHandler.instance()
            .bus()
            .register(new coint.client.chat.ClientChatChannels());
        FMLCommonHandler.instance()
            .bus()
            .register(new ClientWorldTravelEvents());
        FMLCommonHandler.instance()
            .bus()
            .register(new GuiPoll.Ticker());
        MinecraftForge.EVENT_BUS.register(new ClientRestartOverlay());
        MinecraftForge.EVENT_BUS.register(new GuiLiteCraftingConfirm.Listener());
        MinecraftForge.EVENT_BUS.register(new LogisticsPipesNotice());
        MinecraftForge.EVENT_BUS.register(new coint.client.ClientCardsOverlay());
        cpw.mods.fml.client.registry.ClientRegistry
            .bindTileEntitySpecialRenderer(coint.cards.TileCardTable.class, new coint.client.RenderCardTable());
        FMLCommonHandler.instance()
            .bus()
            .register(new coint.client.ClientCards.Disconnect());
        if (Loader.isModLoaded("NotEnoughItems")) {
            coint.supply.SupplyNeiHandler.register();
            ClientEventNei eventNei = new ClientEventNei();
            MinecraftForge.EVENT_BUS.register(eventNei);
            FMLCommonHandler.instance()
                .bus()
                .register(eventNei);
        }
        FMLCommonHandler.instance()
            .bus()
            .register(new SrgbGuard());
        FMLCommonHandler.instance()
            .bus()
            .register(new ClientTransfer.Ticker());
        if (CointConfig.general.battlePassPreview) {
            FMLCommonHandler.instance()
                .bus()
                .register(new CommandBattlePassPreview.Opener());
            net.minecraftforge.client.ClientCommandHandler.instance.registerCommand(new CommandBattlePassPreview());
        }
    }

    @Override
    public void queueWorldTravelGui(PacketOpenWorlds packet) {
        ClientWorldTravelState.queue(packet);
    }

    @Override
    public void receiveChatChannel(coint.chat.PacketChatChannel packet) {
        coint.client.chat.ClientChatChannels.receive(packet);
    }

    @Override
    public void receiveAdminChatAccess(boolean allowed) {
        coint.client.chat.ClientChatChannels.receiveAdminAccess(allowed);
    }

    @Override
    public void receiveEventNei(NetworkManager connection, boolean hidden) {
        if (Loader.isModLoaded("NotEnoughItems")) ClientEventNei.receive(connection, hidden);
    }

    @Override
    public void receiveLiteCraftingPrompt(NetworkManager connection, LiteCraftingMode.Prompt prompt) {
        GuiLiteCraftingConfirm.receive(connection, prompt);
    }

    @Override
    public void receivePoll(NetworkManager connection, PollNetwork.Prompt prompt) {
        GuiPoll.receive(connection, prompt);
    }

    @Override
    public void receivePollReply(NetworkManager connection, PollNetwork.Reply reply) {
        GuiPoll.receive(connection, reply);
    }

    @Override
    public void receiveInventory(NetworkManager connection, InventoryNetwork.Update update) {
        GuiClusterInventory.receive(connection, update);
    }

    @Override
    public void receiveDset(NetworkManager connection, DsetNetwork.Update update) {
        GuiDset.receive(connection, update);
    }

    @Override
    public void receiveOwnInventory(NetworkManager connection, InventoryNetwork.OwnUpdate update) {
        GuiClusterInventory.receiveOwn(connection, update);
    }

    @Override
    public void receiveTeamHistory(coint.cluster.PacketTeamHistory packet) {
        coint.client.GuiTeamHistory.receive(packet);
    }

    @Override
    public void setPDimRewardBlockedClient(boolean blocked) {
        pdimRewardBlocked = blocked;
    }

    @Override
    public boolean isPDimRewardBlockedClient() {
        return pdimRewardBlocked;
    }
}
