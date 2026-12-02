package coint.mixin.serverutilities;

import net.minecraft.entity.player.EntityPlayerMP;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.sugar.Local;

import coint.integration.serverutilities.RandomTeleport;
import serverutils.data.TeleportType;
import serverutils.lib.data.Universe;
import serverutils.lib.math.TeleporterDimPos;
import serverutils.task.TeleportTask;

@Mixin(value = TeleportTask.class, remap = false)
public abstract class MixinRtpTeleportTask {

    @Shadow
    @Final
    private TeleportType teleportType;

    @Shadow
    @Final
    private TeleporterDimPos teleporter;

    @Inject(
        method = "execute",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/entity/player/EntityPlayerMP;mountEntity(Lnet/minecraft/entity/Entity;)V",
            remap = true),
        cancellable = true)
    private void cointcore$verifyRandomLanding(Universe universe, CallbackInfo ci, @Local EntityPlayerMP player) {
        if (teleportType == TeleportType.RTP && !RandomTeleport.validateDestination(player, teleporter)) {
            RandomTeleport.failed(player);
            ci.cancel();
        }
    }
}
