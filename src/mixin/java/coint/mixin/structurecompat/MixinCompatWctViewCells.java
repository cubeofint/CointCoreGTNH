package coint.mixin.structurecompat;

import net.minecraft.item.ItemStack;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import appeng.api.implementations.tiles.IViewCellStorage;
import appeng.items.contents.WirelessTerminalViewCells;
import coint.CointCore;

@Pseudo
@Mixin(targets = "net.glease.structurecompat.CompatWCT$1", remap = false)
public abstract class MixinCompatWctViewCells {

    @Unique
    private static final boolean cointcore$hasLegacyViewCells = CointCore.class.getClassLoader()
        .getResource("net/p455w0rd/wirelesscraftingterminal/common/inventory/WCTInventoryViewCell.class") != null;

    @Inject(method = "getViewCellStorage", at = @At("HEAD"), cancellable = true, require = 0)
    private void cointcore$readMergedAe2ViewCells(ItemStack stack, CallbackInfoReturnable<IViewCellStorage> callback) {
        // Merged AE2 still declares the ae2wct mod ID and stores the filters in its own inventory class.
        if (!cointcore$hasLegacyViewCells) {
            callback.setReturnValue(() -> new WirelessTerminalViewCells(stack));
        }
    }
}
