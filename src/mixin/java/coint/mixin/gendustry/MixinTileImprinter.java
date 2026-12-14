package coint.mixin.gendustry;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

@Pseudo
@Mixin(targets = "net.bdew.gendustry.machines.imprinter.TileImprinter", remap = false)
public abstract class MixinTileImprinter {

    // Forestry can resolve an individual without NBT. Gendustry writes Genome directly into its output copy.
    @ModifyExpressionValue(
        method = "tryStart()Z",
        at = { @At(value = "INVOKE", target = "Lnet/minecraft/item/ItemStack;copy()Lnet/minecraft/item/ItemStack;"),
            @At(
                value = "INVOKE",
                target = "Lnet/minecraft/item/ItemStack;func_77946_l()Lnet/minecraft/item/ItemStack;") },
        remap = false,
        require = 1,
        allow = 1)
    private ItemStack cointcore$ensureImprinterOutputTag(ItemStack output) {
        if (output.getTagCompound() == null) {
            output.setTagCompound(new NBTTagCompound());
        }
        return output;
    }
}
