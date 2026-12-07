package coint.mixin.serverutilities;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import coint.cluster.GuestGuard;
import serverutils.data.ClaimedChunks;

@Mixin(value = ClaimedChunks.class, remap = false)
public abstract class MixinClaimedChunksHubInteractions {

    @WrapOperation(
        method = "onPlayerInteraction",
        at = @At(
            value = "INVOKE",
            target = "Lserverutils/data/ClaimedChunks;blockBlockInteractions(Lnet/minecraft/entity/player/EntityPlayer;IIII)Z"),
        require = 0)
    private static boolean cointcore$checkPublicHubInteraction(EntityPlayer player, int x, int y, int z, int meta,
        Operation<Boolean> original, PlayerInteractEvent event) {
        // SU may handle this event before GuestGuard because both subscribers have the same priority.
        return GuestGuard.publicHubInteractionBlock(event) == null && original.call(player, x, y, z, meta);
    }
}
