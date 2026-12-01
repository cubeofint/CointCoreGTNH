package coint.mixin.minecraft;

import java.util.Date;

import net.minecraft.server.management.UserListBansEntry;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

import com.mojang.authlib.GameProfile;

@Mixin(UserListBansEntry.class)
public abstract class MixinUserListBanStart {

    @ModifyArgs(
        method = "<init>(Lcom/mojang/authlib/GameProfile;Ljava/util/Date;Ljava/lang/String;Ljava/util/Date;Ljava/lang/String;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/management/BanEntry;<init>(Ljava/lang/Object;Ljava/util/Date;Ljava/lang/String;Ljava/util/Date;Ljava/lang/String;)V"))
    private static void cointcore$useBanStartDate(Args args, GameProfile player, Date created, String source,
        Date expiry, String reason) {
        // The 1.7.10 constructor forwards expiry for both dates.
        args.set(1, created);
    }
}
