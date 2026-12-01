package coint.mixin.serverutilities;

import java.util.UUID;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import coint.cluster.PlayerInventoryAccess;
import serverutils.invsee.InvseeContainer;
import serverutils.lib.data.ForgePlayer;

@Mixin(value = InvseeContainer.class, remap = false)
public abstract class MixinInvseeContainerTarget implements PlayerInventoryAccess.LocalView {

    @Shadow
    @Final
    private ForgePlayer otherPlayer;

    @Override
    public boolean cointcore$views(UUID target) {
        return otherPlayer != null && target.equals(otherPlayer.getId());
    }
}
