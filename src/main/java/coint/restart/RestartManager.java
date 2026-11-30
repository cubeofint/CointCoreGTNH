package coint.restart;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;
import net.minecraft.world.WorldServer;
import net.minecraft.world.storage.ThreadedFileIOBase;

import coint.CointConfig;
import coint.CointCore;
import coint.cluster.ClusterHub;
import coint.network.WorldTravelNetwork;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

public final class RestartManager {

    public static final RestartManager INSTANCE = new RestartManager();

    private static final DateTimeFormatter AUTO_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

    private enum Phase {
        IDLE,
        COUNTDOWN,
        WAITING_BACKUP,
        BACKUP,
        STOPPING
    }

    private enum Source {
        NONE,
        MANUAL,
        AUTO
    }

    private Phase phase = Phase.IDLE;
    private Source source = Source.NONE;
    private long targetMillis;
    private int lastSecond = -1;
    private boolean joinsLocked;
    private boolean cancelAfterBackup;
    private ServerUtilitiesBackup backupApi;
    private ServerUtilitiesBackup.Job backupJob;
    private long backupStartedAt;
    private long autoSkipUntilMillis;
    private int autoCheckTicks;
    private String autoConfigFingerprint = "";

    private RestartManager() {}

    public synchronized String schedule(long seconds) {
        if (phase == Phase.BACKUP || phase == Phase.STOPPING) {
            return "Финальная стадия рестарта уже запущена.";
        }

        targetMillis = System.currentTimeMillis() + Math.max(0L, seconds) * 1000L;
        phase = Phase.COUNTDOWN;
        source = Source.MANUAL;
        lastSecond = -1;
        unlockJoins();
        cancelAfterBackup = false;
        backupJob = null;
        backupStartedAt = 0L;

        int remaining = getRemainingSeconds();
        MinecraftServer server = MinecraftServer.getServer();
        broadcastChat(server, "§c[Restart] §fРучной рестарт запланирован через §e" + formatDuration(remaining) + "§f.");
        broadcastState(true, remaining, "countdown");
        CointCore.LOG.info("[Restart] Manual restart scheduled in {} seconds", seconds);
        return "Ручной рестарт запланирован через " + formatDuration(remaining) + ".";
    }

    public synchronized String cancel() {
        if (phase == Phase.IDLE) {
            return "Запланированного рестарта нет.";
        }
        if (phase == Phase.STOPPING) {
            return "Сервер уже завершает работу.";
        }
        if (phase == Phase.BACKUP) {
            cancelAfterBackup = true;
            return "Отмена принята. Текущий бэкап завершится, после чего сервер останется запущенным.";
        }

        MinecraftServer server = MinecraftServer.getServer();
        boolean automatic = source == Source.AUTO;
        if (automatic) {
            autoSkipUntilMillis = Math.max(autoSkipUntilMillis, targetMillis + 60_000L);
        }
        clear(false);
        broadcastChat(
            server,
            automatic ? "§a[Restart] §fТекущий автоматический рестарт отменён."
                : "§a[Restart] §fЗапланированный рестарт отменён.");
        broadcastState(false, 0, "");
        return automatic ? "Текущий автоматический рестарт отменён." : "Рестарт отменён.";
    }

    public synchronized String getStatus() {
        switch (phase) {
            case IDLE:
                return CointConfig.restart.autoEnabled ? "Автоматический рестарт пока не рассчитан."
                    : "Рестарт не запланирован.";
            case COUNTDOWN:
                return (source == Source.AUTO ? "До автоматического рестарта: " : "До рестарта: ")
                    + formatDuration(getRemainingSeconds())
                    + ".";
            case WAITING_BACKUP:
                return "Рестарт: сохранение завершено, ожидается освобождение системы бэкапов.";
            case BACKUP:
                return cancelAfterBackup ? "Рестарт отменён, ожидается завершение текущего бэкапа."
                    : "Рестарт: создаётся финальный бэкап.";
            case STOPPING:
                return "Резервная копия готова, сервер завершает работу.";
            default:
                return "Рестарт не запланирован.";
        }
    }

    public synchronized String getTabStatus() {
        if (phase == Phase.COUNTDOWN) {
            int remaining = getRemainingSeconds();
            String color = remaining <= 300 ? "&c" : remaining <= 1800 ? "&e" : "&a";
            return "&7До рестарта: " + color + formatDuration(remaining);
        }
        if (phase == Phase.WAITING_BACKUP || phase == Phase.BACKUP || phase == Phase.STOPPING) {
            return "&cИдёт рестарт...";
        }
        return "";
    }

    @SubscribeEvent
    public synchronized void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || phase == Phase.STOPPING) {
            return;
        }

        MinecraftServer server = MinecraftServer.getServer();
        if (server == null) {
            return;
        }

        if (++autoCheckTicks >= 20) {
            autoCheckTicks = 0;
            refreshAutomaticSchedule(server);
        }

        if (phase == Phase.IDLE) {
            return;
        }

        if (phase == Phase.COUNTDOWN) {
            tickCountdown(server);
            return;
        }

        if (phase == Phase.WAITING_BACKUP) {
            tryStartFinalBackup(server);
            return;
        }

        if (phase == Phase.BACKUP) {
            tickBackup(server);
        }
    }

    @SubscribeEvent
    public synchronized void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.player instanceof EntityPlayerMP player)) {
            return;
        }
        if (joinsLocked) {
            if (!ClusterHub.sendToHub(player)) {
                player.playerNetServerHandler.kickPlayerFromServer("§cИдёт рестарт. Зайдите через пару минут.");
            }
            return;
        }
        if (phase == Phase.COUNTDOWN) {
            WorldTravelNetwork.syncRestartState(player, true, getRemainingSeconds(), "countdown");
        }
    }

    public synchronized void reset() {
        // The server is stopping: a lock ends with it, not called off.
        joinsLocked = false;
        autoSkipUntilMillis = 0L;
        autoConfigFingerprint = "";
        autoCheckTicks = 0;
        clear(false);
    }

    private void refreshAutomaticSchedule(MinecraftServer server) {
        String fingerprint = buildAutoConfigFingerprint();

        if (!server.isDedicatedServer() || !CointConfig.restart.autoEnabled
            || CointConfig.restart.autoTimes == null
            || CointConfig.restart.autoTimes.length == 0) {
            if (source == Source.AUTO && phase == Phase.COUNTDOWN) {
                clear(true);
            }
            autoConfigFingerprint = fingerprint;
            return;
        }

        if (source == Source.MANUAL || phase == Phase.WAITING_BACKUP || phase == Phase.BACKUP) {
            autoConfigFingerprint = fingerprint;
            return;
        }

        if (source == Source.AUTO && phase == Phase.COUNTDOWN && fingerprint.equals(autoConfigFingerprint)) {
            return;
        }

        long next = findNextAutomaticRestartMillis();
        autoConfigFingerprint = fingerprint;
        if (next <= 0L) {
            if (source == Source.AUTO && phase == Phase.COUNTDOWN) {
                clear(true);
            }
            return;
        }

        targetMillis = next;
        phase = Phase.COUNTDOWN;
        source = Source.AUTO;
        lastSecond = -1;
        unlockJoins();
        cancelAfterBackup = false;
        backupJob = null;
        backupStartedAt = 0L;

        int remaining = getRemainingSeconds();
        broadcastState(true, remaining, "countdown");
        CointCore.LOG
            .info("[Restart] Next automatic restart scheduled in {} ({})", formatDuration(remaining), new Date(next));
    }

    private long findNextAutomaticRestartMillis() {
        String[] times = CointConfig.restart.autoTimes;
        if (times == null || times.length == 0) {
            return -1L;
        }

        ZoneId zone = ZoneId.systemDefault();
        LocalDateTime now = LocalDateTime.now(zone);
        long nowMillis = System.currentTimeMillis();
        long threshold = Math.max(nowMillis + 1000L, autoSkipUntilMillis);
        long best = Long.MAX_VALUE;

        for (String raw : times) {
            LocalTime time = parseAutoTime(raw);
            if (time == null) {
                continue;
            }

            LocalDate date = now.toLocalDate();
            LocalDateTime candidate = LocalDateTime.of(date, time);
            long millis = candidate.atZone(zone)
                .toInstant()
                .toEpochMilli();
            if (millis <= threshold) {
                candidate = LocalDateTime.of(date.plusDays(1), time);
                millis = candidate.atZone(zone)
                    .toInstant()
                    .toEpochMilli();
            }
            if (millis < best) {
                best = millis;
            }
        }

        return best == Long.MAX_VALUE ? -1L : best;
    }

    private static LocalTime parseAutoTime(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.equals("24:00")) {
            return LocalTime.MIDNIGHT;
        }
        try {
            return LocalTime.parse(value, AUTO_TIME_FORMAT);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static String buildAutoConfigFingerprint() {
        StringBuilder builder = new StringBuilder(Boolean.toString(CointConfig.restart.autoEnabled));
        if (CointConfig.restart.autoTimes != null) {
            for (String value : CointConfig.restart.autoTimes) {
                builder.append('|')
                    .append(value == null ? "" : value.trim());
            }
        }
        return builder.toString();
    }

    private void tickCountdown(MinecraftServer server) {
        int remaining = getRemainingSeconds();
        if (remaining != lastSecond) {
            lastSecond = remaining;
            broadcastState(true, remaining, "countdown");
        }

        if (remaining <= 10 && !joinsLocked) {
            if (backupApi == null) {
                try {
                    backupApi = ServerUtilitiesBackup.detect();
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    CointCore.LOG.error("[Restart] Could not resolve the ServerUtilities backup API", failure);
                    failAndUnlock(server);
                    return;
                }
            }
            joinsLocked = true;
            sendAllAway(server);
        }

        if (remaining > 0) {
            return;
        }

        // Whoever didn't make it to the hub by now (a client that didn't reconnect) is disconnected.
        kickAll(server);
        broadcastState(true, 0, "restarting");
        try {
            saveEverything(server);
        } catch (Exception e) {
            CointCore.LOG.error("[Restart] Failed to save worlds before backup", e);
            failAndUnlock(server);
            return;
        }

        phase = Phase.WAITING_BACKUP;
        tryStartFinalBackup(server);
        if (phase == Phase.WAITING_BACKUP) {
            CointCore.LOG.info("[Restart] Waiting for an already running ServerUtilities backup");
        }
    }

    private void tryStartFinalBackup(MinecraftServer server) {
        try {
            if (backupApi.isBusy()) return;
            long start = System.currentTimeMillis();
            String name = "restart-" + new SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.ROOT).format(new Date(start));
            ServerUtilitiesBackup.Job job = backupApi.start(server, name);
            if (job == null) return;

            backupJob = job;
            backupStartedAt = start;
            phase = Phase.BACKUP;
            CointCore.LOG.info("[Restart] Started final backup {}", name);
        } catch (Exception | LinkageError failure) {
            CointCore.LOG.error("[Restart] Could not start ServerUtilities backup", failure);
            failAndUnlock(server);
        }
    }

    private void tickBackup(MinecraftServer server) {
        if (System.currentTimeMillis() - backupStartedAt < 1500L) {
            return;
        }

        File backupFile;
        try {
            backupFile = backupJob.poll();
            if (backupFile == null) return;
            if (!backupFile.isFile() || backupFile.length() <= 0L) {
                throw new IOException("Final backup archive was not created: " + backupFile);
            }
        } catch (Exception | LinkageError failure) {
            CointCore.LOG.error("[Restart] Final backup failed", failure);
            failAndUnlock(server);
            return;
        }

        if (cancelAfterBackup) {
            CointCore.LOG.info("[Restart] Backup completed, restart was cancelled");
            clear(true);
            broadcastChat(server, "§a[Restart] §fРестарт отменён. Вход на сервер снова открыт.");
            return;
        }

        phase = Phase.STOPPING;
        broadcastState(true, 0, "restarting");
        CointCore.LOG.info("[Restart] Final backup verified at {}. Stopping server.", backupFile.getAbsolutePath());
        server.initiateShutdown();
    }

    private void failAndUnlock(MinecraftServer server) {
        clear(true);
        broadcastChat(server, "§c[Restart] §fРестарт отменён. Сервер продолжает работу.");
    }

    /** Logins open again; when they were locked, the restart was called off and the hub sends the players back. */
    private void unlockJoins() {
        if (joinsLocked) {
            ClusterHub.restartAborted();
        }
        joinsLocked = false;
    }

    /** Logins are locked now: the players go to the hub to wait, or are disconnected when there is none. */
    private void sendAllAway(MinecraftServer server) {
        broadcastState(true, 0, "restarting");
        List<?> players = new ArrayList<>(server.getConfigurationManager().playerEntityList);
        int toHub = 0;
        for (Object object : players) {
            if (object instanceof EntityPlayerMP player) {
                if (ClusterHub.sendToHub(player)) {
                    toHub++;
                } else {
                    player.playerNetServerHandler.kickPlayerFromServer("§cИдёт рестарт. Зайдите через пару минут.");
                }
            }
        }
        CointCore.LOG.info(
            "[Restart] Player logins locked: {} players sent to the hub, {} kicked",
            toHub,
            players.size() - toHub);
    }

    private void kickAll(MinecraftServer server) {
        broadcastState(true, 0, "restarting");
        List<?> players = new ArrayList<>(server.getConfigurationManager().playerEntityList);
        for (Object object : players) {
            if (object instanceof EntityPlayerMP player) {
                player.playerNetServerHandler.kickPlayerFromServer("§cИдёт рестарт. Зайдите через пару минут.");
            }
        }
        CointCore.LOG.info("[Restart] Player logins locked and {} players kicked", players.size());
    }

    private static void saveEverything(MinecraftServer server) throws Exception {
        server.getConfigurationManager()
            .saveAllPlayerData();
        for (WorldServer world : server.worldServers) {
            if (world != null) {
                world.saveAllChunks(true, null);
            }
        }
        ThreadedFileIOBase.threadedIOInstance.waitForFinish();
        CointCore.LOG.info("[Restart] All player data and worlds saved");
    }

    private int getRemainingSeconds() {
        long millis = targetMillis - System.currentTimeMillis();
        if (millis <= 0L) {
            return 0;
        }
        long seconds = (millis + 999L) / 1000L;
        return seconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) seconds;
    }

    private static String formatDuration(int seconds) {
        int hours = seconds / 3600;
        int minutes = (seconds % 3600) / 60;
        int secs = seconds % 60;
        if (hours > 0) {
            return String.format(Locale.ROOT, "%dч %02dм %02dс", hours, minutes, secs);
        }
        if (minutes > 0) {
            return String.format(Locale.ROOT, "%dм %02dс", minutes, secs);
        }
        return secs + "с";
    }

    private static void broadcastChat(MinecraftServer server, String message) {
        if (server != null && server.getConfigurationManager() != null) {
            server.getConfigurationManager()
                .sendChatMsg(new ChatComponentText(message));
        }
    }

    private static void broadcastState(boolean active, int seconds, String phase) {
        WorldTravelNetwork.broadcastRestartState(active, seconds, phase);
    }

    private void clear(boolean notify) {
        phase = Phase.IDLE;
        source = Source.NONE;
        targetMillis = 0L;
        lastSecond = -1;
        unlockJoins();
        cancelAfterBackup = false;
        backupJob = null;
        backupStartedAt = 0L;
        if (notify) {
            broadcastState(false, 0, "");
        }
    }
}
