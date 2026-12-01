package coint.commands;

import java.util.Arrays;
import java.util.Date;
import java.util.List;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.PlayerNotFoundException;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.UserListBans;
import net.minecraft.server.management.UserListBansEntry;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;

import com.google.common.base.Joiner;
import com.mojang.authlib.GameProfile;

import coint.cluster.ClusterSanctions;
import coint.player.PlayerLookup;
import coint.util.TimeUtil;
import serverutils.lib.data.ForgePlayer;
import serverutils.lib.data.Universe;
import serverutils.lib.util.permission.DefaultPermissionLevel;
import serverutils.lib.util.permission.PermissionAPI;

public class CommandTBan extends CommandBase {

    public CommandTBan() {
        PermissionAPI.registerNode("cointcore.command.tban", DefaultPermissionLevel.OP, "CointCore tban permission");
    }

    @Override
    public String getCommandName() {
        return "tban";
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        if (sender instanceof EntityPlayer player) {
            return PermissionAPI.hasPermission(player, "cointcore.command.tban");
        }
        return true; // console/RCON
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/tban <player> <time> 'reason' | /tban <player> remove";
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args.length == 1) {
            return getListOfStringsMatchingLastWord(
                args,
                Universe.get()
                    .getPlayers()
                    .stream()
                    .map(ForgePlayer::getName)
                    .toArray(String[]::new));
        }
        if (args.length == 2) {
            return getListOfStringsMatchingLastWord(args, "remove", "1d", "7d", "30d", "perm");
        }
        return super.addTabCompletionOptions(sender, args);
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length == 2 && "remove".equalsIgnoreCase(args[1])) {
            unban(sender, args[0]);
            return;
        }
        if (args.length < 3) {
            throw new WrongUsageException(getCommandUsage(sender));
        }

        // target
        ForgePlayer player = PlayerLookup.exact(args[0]);
        if (player == null && !ClusterSanctions.sharesMutes()) {
            throw new PlayerNotFoundException();
        }

        long durationMs = TimeUtil.parseDuration(args[1]);

        // reason of ban
        String reason = Joiner.on(" ")
            .join(Arrays.copyOfRange(args, 2, args.length))
            .trim()
            .replaceAll("^['\"]|['\"]$", "");
        if (reason.isEmpty()) {
            throw new WrongUsageException("Укажите причину бана");
        }
        if (player == null) {
            ClusterSanctions.withClusterProfile(sender, args[0], profile -> ban(sender, profile, durationMs, reason));
        } else {
            ban(sender, player.profile, durationMs, reason);
        }
    }

    private static void ban(ICommandSender sender, GameProfile profile, long durationMs, String reason) {
        Date started = new Date();
        Date end = durationMs < 0 ? null : new Date(started.getTime() + durationMs);
        UserListBansEntry tbe = new UserListBansEntry(profile, started, sender.getCommandSenderName(), end, reason);
        MinecraftServer ms = MinecraftServer.getServer();
        ms.getConfigurationManager()
            .func_152608_h()
            .func_152687_a(tbe);
        for (Object online : ms.getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) online;
            if (profile.getId()
                .equals(player.getUniqueID())) {
                player.playerNetServerHandler.kickPlayerFromServer(
                    "Вы забанены на сервере!\nПричина: " + reason
                        + (end == null ? "" : "\nБан закончится " + TimeUtil.formatBanExpiry(end)));
                break;
            }
        }

        if (ClusterSanctions.sharesMutes()) return;

        // ban msg
        ChatComponentText message = new ChatComponentText(
            EnumChatFormatting.GOLD + sender.getCommandSenderName()
                + EnumChatFormatting.RESET
                + " забанил "
                + EnumChatFormatting.GOLD
                + profile.getName()
                + EnumChatFormatting.RESET
                + (durationMs < 0 ? " навсегда" : " на " + TimeUtil.formatDuration(durationMs))
                + ": "
                + EnumChatFormatting.YELLOW
                + reason);

        ms.getConfigurationManager()
            .sendChatMsg(message);
    }

    private static void unban(ICommandSender sender, String name) {
        MinecraftServer ms = MinecraftServer.getServer();
        UserListBans bans = ms.getConfigurationManager()
            .func_152608_h();
        // By the name in the ban list first; that also finds a player who never played here.
        GameProfile profile = bans.func_152703_a(name);
        if (profile == null) {
            profile = ClusterSanctions.profileFor(name);
        }
        if (profile == null || !bans.func_152702_a(profile)) {
            sender.addChatMessage(new ChatComponentText(EnumChatFormatting.RED + "Игрок " + name + " не забанен"));
            return;
        }
        // removes by key, so it works on entries of any class
        bans.func_152684_c(profile);
        func_152373_a(sender, null, "commands.unban.success", profile.getName());
    }
}
