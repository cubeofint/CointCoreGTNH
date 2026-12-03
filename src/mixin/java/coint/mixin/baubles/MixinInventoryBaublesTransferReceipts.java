package coint.mixin.baubles;

import net.minecraft.nbt.NBTTagCompound;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import coint.cluster.PlayerInventoryAccess;

@Mixin(targets = "baubles.common.container.InventoryBaubles", remap = false)
public abstract class MixinInventoryBaublesTransferReceipts implements PlayerInventoryAccess.BaubleReceipts {

    @Unique
    private NBTTagCompound cointcore$receipts = new NBTTagCompound();

    @Override
    public NBTTagCompound cointcore$transferReceipts() {
        return cointcore$receipts;
    }

    @Inject(method = "readNBT(Lnet/minecraft/nbt/NBTTagCompound;)V", at = @At("RETURN"))
    private void cointcore$readReceipts(NBTTagCompound data, CallbackInfo ci) {
        cointcore$receipts = (NBTTagCompound) data.getCompoundTag(PlayerInventoryAccess.TRANSFER_RECEIPTS)
            .copy();
    }

    @Inject(method = "saveNBT(Lnet/minecraft/nbt/NBTTagCompound;)V", at = @At("RETURN"))
    private void cointcore$writeReceipts(NBTTagCompound data, CallbackInfo ci) {
        if (!cointcore$receipts.hasNoTags())
            data.setTag(PlayerInventoryAccess.TRANSFER_RECEIPTS, cointcore$receipts.copy());
    }
}
