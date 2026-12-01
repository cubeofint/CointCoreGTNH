package coint.commands;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;

import com.google.common.base.Joiner;

import coint.cluster.ClusterSanctions;
import coint.cluster.ClusterWarnings;
import coint.player.CointPlayer;
import coint.player.Warn;
import coint.util.TimeUtil;
import serverutils.lib.data.ForgePlayer;
import serverutils.lib.data.Universe;
import serverutils.lib.util.permission.DefaultPermissionLevel;
import serverutils.lib.util.permission.PermissionAPI;

public class CommandWarn extends CommandBase {

    public CommandWarn() {
        PermissionAPI.registerNode("cointcore.command.warn", DefaultPermissionLevel.OP, "CointCore warn permission");
    }

    @Override
    public String getCommandName() {
        return "warn";
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        if (sender instanceof EntityPlayer player) {
            return PermissionAPI.hasPermission(player, "cointcore.command.warn");
        }
        return true; // console/RCON
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/warn add <player> 'reason' | /warn get <player> | /warn clear <player> | /warn remove <player> <index>";
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args.length == 1) {
            return getListOfStringsMatchingLastWord(args, "add", "get", "clear", "remove");
        }
        if (args.length == 2) {
            return getListOfStringsMatchingLastWord(
                args,
                Universe.get()
                    .getPlayers()
                    .stream()
                    .map(ForgePlayer::getName)
                    .toArray(String[]::new));
        }
        return super.addTabCompletionOptions(sender, args);
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length < 2) throw new WrongUsageException(getCommandUsage(sender));
        String sub = args[0].toLowerCase(java.util.Locale.ROOT);
        String input = args[1];
        int index = -1;
        String reason = "";
        switch (sub) {
            case "add":
                if (args.length < 3) throw new WrongUsageException(getCommandUsage(sender));
                reason = Joiner.on(" ")
                    .join(Arrays.copyOfRange(args, 2, args.length))
                    .replaceAll("^['\"]|['\"]$", "");
                break;
            case "remove":
                if (args.length < 3) throw new WrongUsageException(getCommandUsage(sender));
                index = parseIntBounded(sender, args[2], 1, Integer.MAX_VALUE) - 1;
                break;
            case "get":
            case "clear":
                break;
            default:
                throw new WrongUsageException(getCommandUsage(sender));
        }

        if (ClusterSanctions.sharesMutes()) {
            int requestedIndex = index;
            ClusterWarnings.command(
                sender,
                input,
                sub,
                index,
                reason,
                (name, warnings) -> reply(sender, name, sub, requestedIndex, warnings));
            return;
        }

        CointPlayer player = CointPlayer.get(input);
        String playerName = player.getName();
        switch (sub) {
            case "add": {
                player.warn(sender, reason);

                if (player.isOnline()) {
                    player.getPlayer()
                        .addChatMessage(
                            new ChatComponentText(
                                EnumChatFormatting.RED + "Вам выдано предупреждение от "
                                    + EnumChatFormatting.GOLD
                                    + sender.getCommandSenderName()
                                    + EnumChatFormatting.RED
                                    + " по причине: "
                                    + EnumChatFormatting.YELLOW
                                    + reason));
                }

                // Broadcast to all players
                ChatComponentText message = new ChatComponentText(
                    EnumChatFormatting.GOLD + sender.getCommandSenderName()
                        + EnumChatFormatting.RESET
                        + " выдал варн "
                        + EnumChatFormatting.GOLD
                        + playerName
                        + EnumChatFormatting.RESET
                        + " по причине: "
                        + EnumChatFormatting.YELLOW
                        + reason);

                MinecraftServer.getServer()
                    .getConfigurationManager()
                    .sendChatMsg(message);

                break;
            }
            case "remove":
                if (index >= player.getWarns()
                    .size()) {
                    sender.addChatMessage(new ChatComponentText("§cВарн с таким номером отсутствует."));
                    return;
                }
                player.unwarn(index);
                break;
            case "clear":
                player.unwarn(-1);
                break;
            default:
                break;
        }
        reply(sender, playerName, sub, index, player.getWarns());
    }

    private static void reply(ICommandSender sender, String name, String action, int index, List<Warn> warnings) {
        switch (action) {
            case "add":
                sender.addChatMessage(new ChatComponentText("Предупреждение выдано игроку " + name));
                break;
            case "remove":
                sender.addChatMessage(new ChatComponentText("Варн №" + (index + 1) + " снят с игрока " + name));
                break;
            case "clear":
                sender.addChatMessage(new ChatComponentText("Предупреждения игрока " + name + " сняты"));
                break;
            default:
                sender.addChatMessage(new ChatComponentText(name + ": " + warnings.size() + " warn(s)"));
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern("dd-MM-yyyy");
                for (int i = 0; i < warnings.size(); i++) {
                    Warn warn = warnings.get(i);
                    ZonedDateTime date = ClusterWarnings.time(warn)
                        .atZone(TimeUtil.getZone());
                    sender.addChatMessage(
                        new ChatComponentText(
                            (i + 1) + ". " + warn.warner + " §a:§r" + date.format(formatter) + " - §e" + warn.reason));
                }
                break;
        }
    }
}
