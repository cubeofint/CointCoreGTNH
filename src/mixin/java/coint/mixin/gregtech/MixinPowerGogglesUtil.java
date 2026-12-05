package coint.mixin.gregtech;

import net.minecraftforge.common.DimensionManager;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import appeng.api.util.DimensionalCoord;
import gregtech.common.powergoggles.PowerGogglesUtil;
import kekztech.common.tileentities.MTELapotronicSuperCapacitor;

@Mixin(value = PowerGogglesUtil.class, remap = false)
public abstract class MixinPowerGogglesUtil {

    @Inject(method = "getLsc", at = @At("HEAD"), cancellable = true)
    private static void cointcore$skipMissingDimension(DimensionalCoord link,
        CallbackInfoReturnable<MTELapotronicSuperCapacitor> cir) {
        // A saved link can point to a personal dimension that exists only on another node.
        if (link != null && !DimensionManager.isDimensionRegistered(link.getDimension())) {
            cir.setReturnValue(null);
        }
    }
}
