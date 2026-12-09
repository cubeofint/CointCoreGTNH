package coint.migration;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import com.google.common.collect.ImmutableSet;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import betterquesting.api.questing.party.IParty;
import betterquesting.api.utils.NBTConverter;
import betterquesting.api.utils.UuidConverter;
import betterquesting.api2.storage.DBEntry;
import betterquesting.handlers.SaveLoadHandler;
import betterquesting.questing.QuestDatabase;
import betterquesting.questing.party.PartyManager;

/** BetterQuesting progress and parties, loaded into the running server. */
final class QuestData {

    private static final Set<String> ARRAY_COUNTERS = ImmutableSet.of(
        "bq_standard:retrieval",
        "bq_standard:optional_retrieval",
        "bq_standard:crafting",
        "bq_standard:fluid",
        "bq_standard:block_break");
    private static final Set<String> SINGLE_COUNTERS = ImmutableSet
        .of("bq_standard:xp", "bq_standard:hunt", "bq_standard:interact_item", "bq_standard:interact_entity");

    private QuestData() {}

    static NBTTagCompound partyOf(UUID player) {
        DBEntry<IParty> entry = PartyManager.INSTANCE.getParty(player);
        return entry == null ? null
            : entry.getValue()
                .writeToNBT(new NBTTagCompound());
    }

    static String progressPath(UUID player) {
        return "betterquesting/QuestProgress/" + player + ".json";
    }

    static NBTTagList readProgress(File file, UUID player) throws IOException {
        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            return readProgress(reader, player);
        } catch (IOException e) {
            throw new IOException("Не удалось прочитать квестовый прогресс " + player + ": " + e.getMessage(), e);
        }
    }

    static NBTTagList readProgress(Reader reader, UUID player) throws IOException {
        try {
            // Daily builds can write compact and legacy records. Use the same decoder as BetterQuesting itself.
            Class<?> codec = Class.forName("betterquesting.storage.PlayerProgressJson");
            Object result = codec.getMethod("readRecord", Reader.class, UUID.class)
                .invoke(null, reader, player);
            return (NBTTagList) result.getClass()
                .getMethod("progress")
                .invoke(result);
        } catch (ClassNotFoundException e) {
            try {
                JsonObject json = new JsonParser().parse(reader)
                    .getAsJsonObject();
                NBTTagCompound tag = NBTConverter.JSONtoNBT_Object(json, new NBTTagCompound(), true);
                if (!tag.hasKey("questProgress", 9)) throw new IOException("Неизвестный формат BetterQuesting");
                return tag.getTagList("questProgress", 10);
            } catch (RuntimeException parseFailure) {
                throw new IOException("Повреждён файл прогресса BetterQuesting", parseFailure);
            }
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof IOException failure) throw failure;
            throw new IOException("Ошибка чтения прогресса BetterQuesting", e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IOException("Не поддерживается формат BetterQuesting", e);
        }
    }

    static Map<UUID, NBTTagList> readArchive(File file, MoveRecord move, String hash,
        Map<String, Map<String, Integer>> targetIds, boolean extendedIds) throws IOException {
        Path path = file.toPath();
        BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class);
        if (!hash.equals(MigrationStorage.sha256(path))) throw new IOException("SHA-256 архива не совпадает");
        Map<UUID, NBTTagList> progress = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(file)) {
            ZipEntry manifestFile = zip.getEntry("migration-manifest.json");
            if (manifestFile == null) throw new IOException("В архиве отсутствует манифест");
            Map<String, Object> manifest;
            try (Reader reader = new InputStreamReader(zip.getInputStream(manifestFile), StandardCharsets.UTF_8)) {
                manifest = MigrationImporter.readManifest(reader);
            }
            if (!move.id.equals(MigrationImporter.str(manifest.get("moveId"))))
                throw new IOException("Архив не относится к этому переносу");
            MigrationMove.validateManifest(move, manifest);
            MigrationRegistryRemap remap = MigrationRegistryRemap.plan(manifest.get("idMap"), targetIds, extendedIds);
            String world = MigrationImporter.str(manifest.get("worldFolder"));
            for (String id : move.players) {
                UUID player = UUID.fromString(id);
                ZipEntry entry = zip.getEntry(world + "/" + progressPath(player));
                if (entry == null) continue;
                try (Reader reader = new InputStreamReader(
                    zip.getInputStream(entry),
                    StandardCharsets.UTF_8.newDecoder())) {
                    NBTTagList quests = readProgress(reader, player);
                    if (remap.size() > 0)
                        for (int i = 0; i < quests.tagCount(); i++) remap.tags(quests.getCompoundTagAt(i));
                    progress.put(player, quests);
                } catch (IOException e) {
                    throw new IOException("Прогресс " + player + " в архиве не прочитан: " + e.getMessage(), e);
                }
            }
        }
        BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class);
        if (before.size() != after.size() || !before.lastModifiedTime()
            .equals(after.lastModifiedTime()) || !Objects.equals(before.fileKey(), after.fileKey()))
            throw new IOException("Архив изменился во время чтения");
        return progress;
    }

    static void ensureProgressLoaded(UUID player) throws IOException {
        try {
            if (!Boolean.TRUE.equals(
                SaveLoadHandler.class.getMethod("ensurePlayerProgressLoaded", UUID.class)
                    .invoke(SaveLoadHandler.INSTANCE, player)))
                throw new IOException("Существующий прогресс BetterQuesting не читается: " + player);
        } catch (NoSuchMethodException ignored) {
            // Older BetterQuesting versions load all saved progress at startup.
        } catch (ReflectiveOperationException e) {
            throw new IOException("Не удалось загрузить прогресс BetterQuesting: " + player, e);
        }
    }

    static void mergeProgress(Map<UUID, NBTTagList> progress, File world, File backup) throws IOException {
        for (UUID player : progress.keySet()) {
            ensureProgressLoaded(player);
            Path file = MigrationStorage.child(world, progressPath(player))
                .toPath();
            if (Files.notExists(file)) continue;
            Path copy = MigrationStorage.child(backup, progressPath(player))
                .toPath();
            Files.createDirectories(copy.getParent());
            Files.copy(file, copy);
        }
        for (Map.Entry<UUID, NBTTagList> entry : progress.entrySet()) {
            UUID player = entry.getKey();
            NBTTagList incoming = entry.getValue();
            if (incoming.tagCount() == 0) continue;
            // The first save waits out any previous asynchronous write for this player.
            saveProgress(player);
            preserveTargetProgress(
                incoming,
                QuestDatabase.INSTANCE.writeProgressToNBT(new NBTTagList(), Collections.singletonList(player)),
                player);
            QuestDatabase.INSTANCE.readProgressFromNBT(incoming, true);
            SaveLoadHandler.INSTANCE.addDirtyPlayers(player);
            saveProgress(player);
        }
    }

    private static void saveProgress(UUID player) throws IOException {
        try {
            SaveLoadHandler.INSTANCE.savePlayerProgress(player)
                .get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread()
                .interrupt();
            throw new IOException("Сохранение BetterQuesting прервано: " + player, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException("Не удалось сохранить прогресс BetterQuesting: " + player, e);
        }
    }

    private static UUID questId(NBTTagCompound progress) {
        return NBTConverter.UuidValueType.QUEST.tryReadId(progress)
            .orElseGet(
                () -> progress.hasKey("questID", 99) ? UuidConverter.convertLegacyId(progress.getInteger("questID"))
                    : null);
    }

    static void preserveTargetProgress(NBTTagList incoming, NBTTagList current, UUID player) {
        Map<UUID, NBTTagCompound> existing = new HashMap<>();
        for (int i = 0; i < current.tagCount(); i++) {
            NBTTagCompound progress = current.getCompoundTagAt(i);
            existing.put(questId(progress), progress);
        }
        String owner = player.toString();
        for (int i = 0; i < incoming.tagCount(); i++) {
            NBTTagCompound source = incoming.getCompoundTagAt(i);
            UUID id = questId(source);
            NBTTagCompound target = existing.get(id);
            if (id == null || target == null) continue;
            NBTTagCompound prior = forPlayer(target.getTagList("completed", 10), owner);
            NBTTagCompound restored = forPlayer(source.getTagList("completed", 10), owner);
            if (prior != null && restored != null && prior.getBoolean("claimed") && !restored.getBoolean("claimed")) {
                restored.setBoolean("claimed", true);
                restored.setLong("timestamp", prior.getLong("timestamp"));
            }
            preserveTaskCounters(source.getTagList("tasks", 10), target.getTagList("tasks", 10), owner);
        }
    }

    private static NBTTagCompound forPlayer(NBTTagList data, String owner) {
        for (int i = 0; i < data.tagCount(); i++) {
            NBTTagCompound entry = data.getCompoundTagAt(i);
            if (owner.equals(entry.getString("uuid"))) return entry;
        }
        return null;
    }

    private static void preserveTaskCounters(NBTTagList incoming, NBTTagList existing, String owner) {
        Map<Integer, NBTTagCompound> current = new HashMap<>();
        for (int i = 0; i < existing.tagCount(); i++) {
            NBTTagCompound task = existing.getCompoundTagAt(i);
            current.put(task.getInteger("index"), task);
        }
        for (int i = 0; i < incoming.tagCount(); i++) {
            NBTTagCompound task = incoming.getCompoundTagAt(i);
            NBTTagCompound prior = current.get(task.getInteger("index"));
            String type = task.getString("taskID");
            if (prior == null || !type.equals(prior.getString("taskID"))) continue;
            NBTTagCompound saved = forPlayer(prior.getTagList("userProgress", 10), owner);
            NBTTagCompound restored = forPlayer(task.getTagList("userProgress", 10), owner);
            if (saved == null || restored == null) continue;
            if (ARRAY_COUNTERS.contains(type) && saved.hasKey("data", 11) && restored.hasKey("data", 11)) {
                int[] before = saved.getIntArray("data"), after = restored.getIntArray("data");
                if (before.length != after.length) continue;
                for (int slot = 0; slot < after.length; slot++) after[slot] = Math.max(before[slot], after[slot]);
                restored.setIntArray("data", after);
            } else if (SINGLE_COUNTERS.contains(type) && saved.hasKey("value", 99) && restored.hasKey("value", 99)) {
                if ("bq_standard:xp".equals(type))
                    restored.setLong("value", Math.max(saved.getLong("value"), restored.getLong("value")));
                else restored.setInteger("value", Math.max(saved.getInteger("value"), restored.getInteger("value")));
            }
        }
    }

    /** Puts the party as it was: its members leave whatever party they are in here first. */
    static void restoreParty(NBTTagCompound tag) {
        IParty party = new betterquesting.questing.party.PartyInstance();
        party.readFromNBT(tag);
        for (UUID member : party.getMembers()) {
            DBEntry<IParty> old = PartyManager.INSTANCE.getParty(member);
            if (old != null) {
                old.getValue()
                    .kickUser(member);
                if (old.getValue()
                    .getMembers()
                    .isEmpty()) {
                    PartyManager.INSTANCE.removeID(old.getID());
                }
            }
        }
        PartyManager.INSTANCE.add(PartyManager.INSTANCE.nextID(), party);
        SaveLoadHandler.INSTANCE.markDirty();
    }

    static void joinParty(UUID player, UUID owner) {
        DBEntry<IParty> destination = PartyManager.INSTANCE.getParty(owner);
        if (destination == null) return;
        DBEntry<IParty> old = PartyManager.INSTANCE.getParty(player);
        if (old != null && java.util.Objects.equals(old.getID(), destination.getID())) return;
        if (old != null) {
            old.getValue()
                .kickUser(player);
            if (old.getValue()
                .getMembers()
                .isEmpty()) PartyManager.INSTANCE.removeID(old.getID());
        }
        destination.getValue()
            .setStatus(player, betterquesting.api.enums.EnumPartyStatus.MEMBER);
        SaveLoadHandler.INSTANCE.addDirtyPlayers(player);
        SaveLoadHandler.INSTANCE.markDirty();
    }

    static void leaveParty(UUID player) {
        DBEntry<IParty> party = PartyManager.INSTANCE.getParty(player);
        if (party == null) return;
        party.getValue()
            .kickUser(player);
        if (party.getValue()
            .getMembers()
            .isEmpty()) PartyManager.INSTANCE.removeID(party.getID());
        SaveLoadHandler.INSTANCE.markDirty();
    }
}
