package coint.integration.discord;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import net.minecraft.server.MinecraftServer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import coint.CointConfig;
import coint.CointCore;
import coint.util.TimeUtil;

public final class DiscordPunishmentWebhook {

    private static final Path CONFIG_PATH = Paths.get("cointcore", "discord-punishments.properties");
    private static final DateTimeFormatter ISSUED_AT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss 'МСК'")
        .withZone(TimeUtil.getZone());
    private static final int FIELD_LIMIT = 1024;
    private static final int MAX_ATTEMPTS = 3;
    private static URL endpoint;
    private static ExecutorService executor;

    private DiscordPunishmentWebhook() {}

    public static synchronized void reload(MinecraftServer server) {
        endpoint = null;
        if (server == null || !server.isDedicatedServer()) return;

        String configuredUrl;
        try (BufferedReader reader = Files.newBufferedReader(CONFIG_PATH, StandardCharsets.UTF_8)) {
            Properties properties = new Properties();
            properties.load(reader);
            configuredUrl = DiscordModerationWebhook.trim(properties.getProperty("webhookUrl"));
        } catch (NoSuchFileException e) {
            configuredUrl = DiscordModerationWebhook.trim(CointConfig.discord.punishmentWebhookUrl);
        } catch (IOException | IllegalArgumentException e) {
            CointCore.LOG.warn("[Discord] Could not read punishment webhook settings from {}", CONFIG_PATH);
            return;
        }
        if (configuredUrl.isEmpty()) return;

        try {
            URI uri = URI.create(configuredUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null
                || uri.getFragment() != null) {
                throw new IllegalArgumentException();
            }
            String separator = uri.getRawQuery() == null ? "?" : "&";
            endpoint = URI.create(configuredUrl + separator + "wait=true")
                .toURL();
        } catch (IllegalArgumentException | IOException e) {
            CointCore.LOG.warn("[Discord] Invalid punishment webhook URL");
        }
    }

    public static synchronized void log(String type, String player, String issuer, String reason, long issuedAt,
        Long expiresAt) {
        URL target = endpoint;
        if (target == null) return;

        byte[] body = payload(type, player, issuer, reason, issuedAt, expiresAt).toString()
            .getBytes(StandardCharsets.UTF_8);
        if (executor == null) {
            executor = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "CointCore-DiscordPunishments");
                thread.setDaemon(true);
                return thread;
            });
        }
        executor.execute(() -> post(target, body));
    }

    private static JsonObject payload(String type, String player, String issuer, String reason, long issuedAt,
        Long expiresAt) {
        JsonArray fields = new JsonArray();
        addField(fields, "Дата и время выдачи", ISSUED_AT.format(Instant.ofEpochMilli(issuedAt)));
        addField(fields, "Ник нарушителя", player);
        addField(fields, "Модератор", issuer);
        addField(fields, "Срок", expiresAt == null ? "Навсегда" : TimeUtil.formatDuration(expiresAt - issuedAt));
        addField(fields, "Причина", reason);

        JsonObject embed = new JsonObject();
        embed.addProperty("title", type);
        embed.add("fields", fields);
        JsonArray embeds = new JsonArray();
        embeds.add(embed);

        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray());
        JsonObject payload = new JsonObject();
        payload.add("embeds", embeds);
        payload.add("allowed_mentions", mentions);
        return payload;
    }

    private static void addField(JsonArray fields, String name, String value) {
        String cleaned = DiscordModerationWebhook.stripFormatting(value)
            .trim();
        if (cleaned.isEmpty()) cleaned = "Не указано";
        if (cleaned.length() > FIELD_LIMIT) {
            int end = FIELD_LIMIT - 1;
            if (Character.isHighSurrogate(cleaned.charAt(end - 1))) end--;
            cleaned = cleaned.substring(0, end) + "…";
        }
        JsonObject field = new JsonObject();
        field.addProperty("name", name);
        field.addProperty("value", cleaned);
        fields.add(field);
    }

    private static void post(URL endpoint, byte[] body) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS && !Thread.currentThread()
            .isInterrupted(); attempt++) {
            long delay = 1000;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) endpoint.openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                connection.setRequestProperty("User-Agent", "CointCoreGTNH");
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body);
                }

                int status = connection.getResponseCode();
                if (status >= 200 && status < 300) return;
                if (attempt == MAX_ATTEMPTS || status != 429 && (status < 500 || status >= 600)) {
                    CointCore.LOG.warn("[Discord] Punishment webhook returned HTTP {}", status);
                    return;
                }
                if (status == 429) delay = retryDelay(connection.getHeaderField("Retry-After"));
            } catch (IOException e) {
                if (attempt == MAX_ATTEMPTS) {
                    CointCore.LOG.warn(
                        "[Discord] Punishment webhook request failed: {}",
                        e.getClass()
                            .getSimpleName());
                    return;
                }
            } finally {
                if (connection != null) connection.disconnect();
            }

            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
                return;
            }
        }
    }

    private static long retryDelay(String header) {
        if (header != null) {
            try {
                double seconds = Double.parseDouble(header);
                if (Double.isFinite(seconds) && seconds >= 0) return Math.max(250, (long) Math.ceil(seconds * 1000));
            } catch (NumberFormatException ignored) {}
        }
        return 1000;
    }

    public static synchronized void shutdown() {
        endpoint = null;
        if (executor == null) return;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                CointCore.LOG.warn("[Discord] Some punishment webhook requests did not finish before shutdown");
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread()
                .interrupt();
        } finally {
            executor = null;
        }
    }
}
