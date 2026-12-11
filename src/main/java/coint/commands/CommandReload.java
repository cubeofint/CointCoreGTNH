package coint.commands;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;

import coint.CointConfig;
import coint.epochsync.EpochRegistry;
import coint.integration.discord.DiscordPunishmentWebhook;
import coint.integration.serverutilities.RanksManager;
import coint.worldtravel.WorldTravelManager;
import serverutils.lib.util.permission.DefaultPermissionLevel;
import serverutils.lib.util.permission.PermissionAPI;

public class CommandReload extends CommandBase {

    public CommandReload() {
        PermissionAPI
            .registerNode("cointcore.command.reload", DefaultPermissionLevel.OP, "CointCore epochs reload permission");
    }

    @Override
    public String getCommandName() {
        return "coint_reload";
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        if (sender instanceof EntityPlayer player) {
            return PermissionAPI.hasPermission(player, "cointcore.command.reload");
        }
        return true;
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/coint_reload epoch|config|worlds";
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length < 1) {
            throw new WrongUsageException(getCommandUsage(sender));
        }

        switch (args[0]) {
            case "epoch": {
                EpochRegistry.INST.reload();
                RanksManager.get()
                    .reload();
                RanksManager.get()
                    .updateRanks();
                return;
            }
            case "config": {
                CointConfig.reload();
                DiscordPunishmentWebhook.reload(MinecraftServer.getServer());
                sender.addChatMessage(new ChatComponentText("Reloaded"));
                return;
            }
            case "worlds": {
                boolean ok = WorldTravelManager.reload();
                sender.addChatMessage(
                    new ChatComponentText(ok ? "World travel config reloaded" : "World travel config reload failed"));
                return;
            }
            default: {
                throw new WrongUsageException(getCommandUsage(sender));
            }
        }
    }
}
