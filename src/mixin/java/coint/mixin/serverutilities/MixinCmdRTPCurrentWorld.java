package coint.mixin.serverutilities;

import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import coint.integration.serverutilities.RandomTeleport;
import serverutils.command.tp.CmdRTP;

@Mixin(value = CmdRTP.class, remap = false)
public abstract class MixinCmdRTPCurrentWorld {

    @Inject(method = "processCommand", at = @At("HEAD"), cancellable = true, remap = true)
    private void cointcore$rtpInCurrentWorld(ICommandSender sender, String[] args, CallbackInfo ci) {
        if (!(sender instanceof EntityPlayerMP player)) return;
        RandomTeleport.request(player);
        ci.cancel();
    }
}
