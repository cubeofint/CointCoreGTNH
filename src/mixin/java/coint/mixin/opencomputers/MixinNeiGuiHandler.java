package coint.mixin.opencomputers;

import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemStack;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import codechicken.nei.api.INEIGuiHandler;

@Pseudo
@Mixin(targets = "li.cil.oc.integration.nei.GuiHandler", remap = false)
public abstract class MixinNeiGuiHandler {

    // OC's fallback calls the interface default with an invalid invokespecial reference.
    // The default returns false, so NEI can continue to the next registered handler.
    @Redirect(
        method = "handleDragNDrop(Lnet/minecraft/client/gui/inventory/GuiContainer;IILnet/minecraft/item/ItemStack;I)Z",
        at = @At(
            value = "INVOKE",
            target = "Lcodechicken/nei/api/INEIGuiHandler;handleDragNDrop(Lnet/minecraft/client/gui/inventory/GuiContainer;IILnet/minecraft/item/ItemStack;I)Z"),
        require = 0)
    private boolean cointcore$skipDragOutsideDatabase(INEIGuiHandler handler, GuiContainer gui, int x, int y,
        ItemStack dragged, int button) {
        return false;
    }
}
