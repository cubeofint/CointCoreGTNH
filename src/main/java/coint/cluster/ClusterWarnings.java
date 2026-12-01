package coint.cluster;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.ChatComponentText;

import com.google.gson.Gson;

import coint.player.CointPlayer;
import coint.player.Warn;

/** One authoritative warning history for each UUID. Mutations of that history and its announcements commit together. */
public final class ClusterWarnings {

    private static final Gson GSON = new Gson();

    private ClusterWarnings() {}

    static void createTable(Statement s) throws SQLException {
        s.executeUpdate(
            "CREATE TABLE IF NOT EXISTS cluster_warnings (uuid CHAR(36) NOT NULL PRIMARY KEY, "
                + "history MEDIUMTEXT NOT NULL) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
    }

    public static void command(ICommandSender sender, String target, String action, int index, String reason,
        BiConsumer<String, List<Warn>> reply) {
        ClusterSanctions.withClusterProfile(sender, target, profile -> {
            UUID uuid = profile.getId();
            String name = profile.getName();
            List<Warn> legacy = CointPlayer.legacyWarnings(uuid);
            Warn warning = "add".equals(action) ? new Warn(sender, reason) : null;
            String node = ClusterService.nodeId();
            boolean queued = ClusterService.query(db -> db.transaction(c -> {
                State state = lock(c, uuid);
                state.importLegacy(legacy);
                List<Entry> active = state.active();
                switch (action) {
                    case "add":
                        state.entries.add(new Entry(warning));
                        ClusterSanctions.writeNotice(
                            c,
                            node,
                            "warn",
                            name,
                            "§6" + warning.warner + " §rвыдал варн §6" + name + "§r. Причина: §e" + warning.reason);
                        break;
                    case "clear":
                        state.legacyCleared = true;
                        state.entries.clear();
                        break;
                    case "remove":
                        if (index < 0 || index >= active.size()) return null;
                        active.get(index).removed = true;
                        break;
                    default:
                        break;
                }
                save(c, uuid, state);
                List<Warn> result = new ArrayList<>();
                for (Entry entry : state.active()) result.add(entry.warning);
                return result;
            }), rows -> {
                if (rows == null) sender.addChatMessage(new ChatComponentText("§cВарн с таким номером отсутствует."));
                else reply.accept(name, rows);
            }, error -> sender.addChatMessage(new ChatComponentText("§cНе удалось сохранить или прочитать варны.")));
            if (!queued) sender.addChatMessage(new ChatComponentText("§cКластер недоступен."));
        });
    }

    static void onLogin(EntityPlayerMP player) {
        if (!ClusterSanctions.sharesMutes()) return;
        UUID uuid = player.getUniqueID();
        List<Warn> legacy = CointPlayer.legacyWarnings(uuid);
        if (legacy.isEmpty()) return;
        ClusterService.query(db -> db.transaction(c -> {
            State state = lock(c, uuid);
            if (state.importLegacy(legacy)) save(c, uuid, state);
            return null;
        }), ignored -> {}, null);
    }

    private static State lock(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("INSERT IGNORE INTO cluster_warnings VALUES (?, '{}')")) {
            p.setString(1, uuid.toString());
            p.executeUpdate();
        }
        try (PreparedStatement p = c
            .prepareStatement("SELECT history FROM cluster_warnings WHERE uuid = ? FOR UPDATE")) {
            p.setString(1, uuid.toString());
            try (ResultSet r = p.executeQuery()) {
                if (!r.next()) throw new SQLException("Missing warning history for " + uuid);
                return GSON.fromJson(r.getString(1), State.class);
            }
        }
    }

    private static void save(Connection c, UUID uuid, State state) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("UPDATE cluster_warnings SET history = ? WHERE uuid = ?")) {
            p.setString(1, GSON.toJson(state));
            p.setString(2, uuid.toString());
            p.executeUpdate();
        }
    }

    public static Instant time(Warn warning) {
        try {
            return warning.timestamp == null ? Instant.EPOCH : Instant.parse(warning.timestamp);
        } catch (DateTimeParseException badLegacyTime) {
            return Instant.EPOCH;
        }
    }

    private static final class State {

        private final List<Entry> entries = new ArrayList<>();
        private boolean legacyCleared;

        private boolean importLegacy(List<Warn> local) {
            if (legacyCleared || local.isEmpty()) return false;
            Set<String> seen = new HashSet<>();
            for (Entry entry : entries) seen.add(GSON.toJson(entry.warning));
            boolean changed = false;
            for (Warn warning : local) {
                if (seen.add(GSON.toJson(warning))) {
                    entries.add(new Entry(warning));
                    changed = true;
                }
            }
            return changed;
        }

        private List<Entry> active() {
            List<Entry> list = new ArrayList<>();
            for (Entry entry : entries) if (!entry.removed) list.add(entry);
            list.sort(Comparator.comparing(entry -> time(entry.warning)));
            return list;
        }
    }

    private static final class Entry {

        private final Warn warning;
        private boolean removed;

        private Entry(Warn warning) {
            this.warning = warning;
        }
    }
}
