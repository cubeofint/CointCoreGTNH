package coint.player;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.LinkedList;
import java.util.List;
import java.util.UUID;

import net.minecraft.command.ICommandSender;
import net.minecraft.command.PlayerNotFoundException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.util.Constants;

import coint.CointCore;
import coint.events.MuteHandler;
import serverutils.lib.data.ForgePlayer;
import serverutils.lib.data.Universe;
import serverutils.lib.util.NBTUtils;

public class CointPlayer {

    private static final String NBT_DATA = CointCore.MOD_ID + ".data";
    private static final String NBT_WARN = "warns";
    private static final String NBT_MUTE = "mute";

    ForgePlayer player;

    Mute mute;
    LinkedList<Warn> warns;

    public static NBTTagCompound getOfflineNBT(UUID uuid) {
        NBTTagCompound nbt;
        try {
            File w = MinecraftServer.getServer()
                .worldServerForDimension(0)
                .getSaveHandler()
                .getWorldDirectory();
            File pdir = new File(w, "playerdata");
            File dat = new File(pdir, uuid.toString() + ".dat");
            if (!dat.isFile()) return null;
            try (FileInputStream stream = new FileInputStream(dat)) {
                NBTTagCompound root = CompressedStreamTools.readCompressed(stream);
                NBTTagCompound persisted = root.getCompoundTag("ForgeData")
                    .getCompoundTag(EntityPlayer.PERSISTED_NBT_TAG);
                if (!persisted.hasKey(NBT_DATA)) persisted = root.getCompoundTag(EntityPlayer.PERSISTED_NBT_TAG);
                nbt = persisted.getCompoundTag(NBT_DATA);
            }
        } catch (Exception e) {
            CointCore.LOG.warn("NBT {} read problem", uuid);
            CointCore.LOG.error(e.getMessage());
            return null;
        }

        return nbt;
    }

    public static void saveOfflineNBT(UUID uuid, NBTTagCompound nbt) {
        try {
            File w = MinecraftServer.getServer()
                .worldServerForDimension(0)
                .getSaveHandler()
                .getWorldDirectory();
            File pdir = new File(w, "playerdata");
            File dat = new File(pdir, uuid.toString() + ".dat");
            NBTTagCompound base;
            try (FileInputStream fis = new FileInputStream(dat)) {
                base = CompressedStreamTools.readCompressed(fis);
            }
            NBTTagCompound forge = base.getCompoundTag("ForgeData");
            NBTTagCompound persisted = forge.getCompoundTag(EntityPlayer.PERSISTED_NBT_TAG);
            persisted.setTag(NBT_DATA, nbt);
            forge.setTag(EntityPlayer.PERSISTED_NBT_TAG, persisted);
            base.setTag("ForgeData", forge);
            try (FileOutputStream fos = new FileOutputStream(dat)) {
                CompressedStreamTools.writeCompressed(base, fos);
            }
        } catch (Exception e) {
            CointCore.LOG.warn("NBT {} write problem", uuid);
            CointCore.LOG.error(e.getMessage());
        }
    }

    private CointPlayer(ForgePlayer player) {
        this.player = player;

        NBTTagCompound nbt;
        if (player.isOnline()) {
            nbt = NBTUtils.getPersistedData(getPlayer(), true)
                .getCompoundTag(NBT_DATA);
        } else {
            nbt = getOfflineNBT(player.getId());
            if (nbt == null) throw new PlayerNotFoundException();
        }

        warns = readWarnings(nbt);
        if (nbt.hasKey(NBT_MUTE, Constants.NBT.TAG_COMPOUND)) {
            NBTTagCompound nbtMute = nbt.getCompoundTag(NBT_MUTE);
            mute = new Mute();
            mute.muter = nbtMute.getString("muter");
            mute.reason = nbtMute.getString("reason");
            mute.expiresAt = nbtMute.getLong("expiresAt");
            MuteHandler.muted.add(this);
        }
    }

    /** Read previously stored warnings without registering a new live mute or modifying player data. */
    public static List<Warn> legacyWarnings(UUID uuid) {
        ForgePlayer player = Universe.get()
            .getPlayer(uuid);
        if (player == null || !player.isOnline()) return readWarnings(getOfflineNBT(uuid));
        NBTTagCompound data = NBTUtils.getPersistedData(player.getPlayer(), false);
        return readWarnings(data == null ? null : data.getCompoundTag(NBT_DATA));
    }

    private static LinkedList<Warn> readWarnings(NBTTagCompound nbt) {
        LinkedList<Warn> warnings = new LinkedList<>();
        if (nbt == null) return warnings;
        if (nbt.hasKey(NBT_WARN, Constants.NBT.TAG_LIST)) {
            NBTTagList nbtWarns = nbt.getTagList(NBT_WARN, Constants.NBT.TAG_COMPOUND);
            for (int i = 0; i < nbtWarns.tagCount(); i++) {
                NBTTagCompound nbtWarn = nbtWarns.getCompoundTagAt(i);
                Warn warn = new Warn();
                warn.warner = nbtWarn.getString("warner");
                warn.reason = nbtWarn.getString("reason");
                warn.timestamp = nbtWarn.getString("timestamp");
                warnings.add(warn);
            }
        }

        return warnings;
    }

    private void save() {
        NBTTagCompound nbt = new NBTTagCompound();

        if (warns != null) {
            NBTTagList nbtWarns = new NBTTagList();
            for (Warn warn : warns) {
                NBTTagCompound nbtWarn = new NBTTagCompound();
                nbtWarn.setString("warner", warn.warner);
                nbtWarn.setString("reason", warn.reason);
                nbtWarn.setString("timestamp", warn.timestamp);
                nbtWarns.appendTag(nbtWarn);
            }
            nbt.setTag(NBT_WARN, nbtWarns);
        }

        if (isMuted()) {
            NBTTagCompound nbtMute = new NBTTagCompound();
            nbtMute.setString("muter", mute.muter);
            nbtMute.setString("reason", mute.reason);
            nbtMute.setLong("expiresAt", mute.expiresAt);
            nbt.setTag(NBT_MUTE, nbtMute);
        }

        if (player.isOnline()) {
            NBTTagCompound base = NBTUtils.getPersistedData(getPlayer(), true);
            base.setTag(NBT_DATA, nbt);
        } else {
            saveOfflineNBT(player.getId(), nbt);
        }
        // player.setPlayerNBT(base);
    }

    public static CointPlayer get(CharSequence nameOrId) {
        ForgePlayer player = PlayerLookup.exact(nameOrId);
        if (player == null) {
            throw new PlayerNotFoundException();
        }
        return new CointPlayer(player);
    }

    public static CointPlayer get(ICommandSender sender) {
        ForgePlayer player = Universe.get()
            .getPlayer(sender);
        return new CointPlayer(player);
    }

    public boolean isOnline() {
        return player.isOnline();
    }

    public EntityPlayerMP getPlayer() {
        return player.getPlayer();
    }

    public String getName() {
        return player.getName();
    }

    public UUID getId() {
        return player.getId();
    }

    public void mute(ICommandSender sender, String reason, long durationMs) {
        mute = new Mute(sender, reason, durationMs);
        save();
        MuteHandler.muted.add(this);
    }

    public void unmute() {
        if (mute != null) {
            mute = null;
            save();
        }
    }

    public boolean isMuted() {
        return mute != null && !mute.isExpired();
    }

    public boolean isMuteExpired() {
        return mute == null || mute.isExpired();
    }

    public Mute getMute() {
        return mute;
    }

    public void warn(ICommandSender sender, String reason) {
        warns.add(new Warn(sender, reason));
        save();
    }

    public void unwarn(int i) {
        if (i < 0) warns.clear();
        else warns.remove(i);
        save();
    }

    public LinkedList<Warn> getWarns() {
        return warns;
    }
}
