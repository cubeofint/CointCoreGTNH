package coint.mixin.serverutilities;

import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import coint.cluster.ClusterInventories;
import serverutils.command.CmdInv;

@Mixin(value = CmdInv.CmdView.class, remap = false)
public abstract class MixinCmdInvCluster {

    @WrapMethod(method = "processCommand", remap = true)
    private void cointcore$viewClusterInventory(ICommandSender sender, String[] args, Operation<Void> original) {
        if (args.length == 2 && "local".equalsIgnoreCase(args[1])) {
            original.call(sender, new String[] { args[0] });
        } else if (args.length != 1 || !(sender instanceof EntityPlayerMP player)
            || !ClusterInventories.open(player, (ICommand) (Object) this, args[0])) {
                original.call(sender, args);
            }
    }
}
