package coint.cluster;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import com.mojang.authlib.GameProfile;

/**
 * The shared database of the server network. Used from the cluster worker thread only: one connection, opened again
 * when it breaks.
 */
final class ClusterDatabase {

    /** Bumped with every change of the tables; {@link #migrate} brings an older database up to it. */
    private static final int SCHEMA_VERSION = 22;
    private static final int VALID_CHECK_SECONDS = 2;

    private final String url, username, password;
    private Connection connection;

    ClusterDatabase(String url, String username, String password) {
        this.url = url;
        this.username = username;
        this.password = password;
    }

    /** The connection, opened (again) if there is none or it broke. */
    Connection connection() throws SQLException {
        if (connection != null) {
            try {
                if (connection.isValid(VALID_CHECK_SECONDS)) {
                    return connection;
                }
            } catch (SQLException ignored) {
                // Opened again below.
            }
            close();
        }
        Properties properties = new Properties();
        properties.setProperty("user", username);
        properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "5000");
        properties.setProperty("socketTimeout", "15000");
        properties.setProperty("tcpKeepAlive", "true");
        properties.setProperty("characterEncoding", "UTF-8");
        // The driver is created directly: DriverManager does not see drivers loaded by the mod class loader.
        Connection opened = new com.mysql.cj.jdbc.Driver().connect(url, properties);
        if (opened == null) {
            throw new SQLException("Not a MySQL url: " + url);
        }
        opened.setAutoCommit(true);
        try {
            migrate(opened);
        } catch (SQLException | RuntimeException e) {
            opened.close();
            throw e;
        }
        connection = opened;
        return opened;
    }

    void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // Nothing left to do with it.
            }
            connection = null;
        }
    }

    private static void migrate(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.executeUpdate(
                "CREATE TABLE IF NOT EXISTS cluster_meta (meta_key VARCHAR(64) NOT NULL PRIMARY KEY, "
                    + "meta_value VARCHAR(255) NOT NULL) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        }
        int version = 0;
        try (PreparedStatement p = c.prepareStatement("SELECT meta_value FROM cluster_meta WHERE meta_key = ?")) {
            p.setString(1, "schema_version");
            try (ResultSet r = p.executeQuery()) {
                if (r.next()) {
                    version = Integer.parseInt(r.getString(1));
                }
            }
        }
        if (version >= SCHEMA_VERSION) {
            return;
        }
        try (Statement s = c.createStatement()) {
            if (version < 1) {
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS cluster_nodes (" + "node_id VARCHAR(64) NOT NULL PRIMARY KEY, "
                        + "display_name VARCHAR(64) NOT NULL, "
                        + "address VARCHAR(128) NOT NULL, "
                        + "online_players INT NOT NULL DEFAULT 0, "
                        + "tps DOUBLE NOT NULL DEFAULT 0, "
                        + "started_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                        + "last_seen TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                        + "stopped BOOLEAN NOT NULL DEFAULT FALSE"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS cluster_players (" + "uuid CHAR(36) NOT NULL PRIMARY KEY, "
                        + "name VARCHAR(32) NOT NULL, "
                        + "node_id VARCHAR(64) NOT NULL, "
                        + "updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                        + "INDEX idx_cluster_players_node (node_id)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS cluster_chat (" + "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, "
                        + "node_id VARCHAR(64) NOT NULL, "
                        + "kind VARCHAR(16) NOT NULL, "
                        + "sender VARCHAR(64) NOT NULL, "
                        + "sender_formatted VARCHAR(512) NOT NULL, "
                        + "text TEXT NOT NULL, "
                        + "created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                        + "INDEX idx_cluster_chat_created (created_at)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            }
            if (version < 2) {
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS cluster_homes (" + "uuid CHAR(36) NOT NULL PRIMARY KEY, "
                        + "name VARCHAR(32) NOT NULL, "
                        + "node_id VARCHAR(64) NOT NULL, "
                        + "updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            }
            if (version < 3) {
                SupplyStore.createTables(s);
            }
            if (version < 4) {
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS cluster_returns (" + "uuid CHAR(36) NOT NULL PRIMARY KEY, "
                        + "name VARCHAR(32) NOT NULL, "
                        + "node_id VARCHAR(64) NOT NULL, "
                        + "created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            }
            if (version < 5) {
                SanctionStore.createTables(s);
            }
            if (version < 6) {
                // Private messages between servers ride on the chat table: who they are for.
                s.executeUpdate("ALTER TABLE cluster_chat ADD COLUMN target VARCHAR(32) NULL");
            }
            if (version < 7) {
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS cluster_seen (" + "uuid CHAR(36) NOT NULL PRIMARY KEY, "
                        + "name VARCHAR(32) NOT NULL, "
                        + "node_id VARCHAR(64) NOT NULL, "
                        + "last_seen TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                        + "INDEX idx_cluster_seen_name (name)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS cluster_arrivals (" + "uuid CHAR(36) NOT NULL PRIMARY KEY, "
                        + "node_id VARCHAR(64) NOT NULL, "
                        + "dim INT NOT NULL, "
                        + "x DOUBLE NOT NULL, "
                        + "y DOUBLE NOT NULL, "
                        + "z DOUBLE NOT NULL, "
                        + "created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            }
            if (version < 8) {
                RemoteMeStore.createTables(s);
            }
            if (version < 9) {
                RemoteMeStore.addData(s);
            }
            if (version < 10) {
                TradeStore.createTables(s);
            }
            if (version < 11) {
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS cluster_moves (" + "uuid CHAR(36) NOT NULL PRIMARY KEY, "
                        + "node_id VARCHAR(64) NOT NULL, "
                        + "created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            }
            if (version < 12) {
                // The name a player shows with in the tab (nickname, rank), and where he stood when last seen.
                s.executeUpdate("ALTER TABLE cluster_players ADD COLUMN display VARCHAR(2048) NULL");
                s.executeUpdate(
                    "ALTER TABLE cluster_seen ADD COLUMN dim INT NULL, ADD COLUMN x DOUBLE NULL, "
                        + "ADD COLUMN y DOUBLE NULL, ADD COLUMN z DOUBLE NULL");
            }
            if (version < 13) {
                AccessStore.createTables(s);
                MigrationCoordinator.createTables(s);
            }
            if (version < 14) {
                try {
                    s.executeUpdate("ALTER TABLE cluster_nodes ADD COLUMN max_players INT NOT NULL DEFAULT 0");
                } catch (SQLException e) {
                    // Another node may have migrated the shared schema concurrently.
                    if (e.getErrorCode() != 1060) throw e;
                }
                SessionStore.createTables(s);
            }
            if (version < 15) PlayerResetStore.createTables(s);
            if (version < 16) {
                try {
                    s.executeUpdate("ALTER TABLE cluster_chat ADD COLUMN sender_epoch VARCHAR(128) NULL");
                } catch (SQLException e) {
                    // Another node may have migrated the shared schema concurrently.
                    if (e.getErrorCode() != 1060) throw e;
                }
            }
            if (version < 17) TeamHistoryStore.createTables(s);
            if (version < 18) ClusterPollStore.createTables(s);
            if (version < 19) {
                SanctionStore.createNoticeTable(s);
                ClusterWarnings.createTable(s);
            }
            if (version < 20) InventoryStore.createTable(s);
            if (version < 21) InventoryStore.addSections(s);
            if (version < 22) InventoryTransferStore.createTable(s);
        }
        try (PreparedStatement p = c.prepareStatement(
            "INSERT INTO cluster_meta (meta_key, meta_value) VALUES ('schema_version', ?) "
                + "ON DUPLICATE KEY UPDATE meta_value = VALUES(meta_value)")) {
            p.setString(1, String.valueOf(SCHEMA_VERSION));
            p.executeUpdate();
        }
    }

    /** Says this server is alive, and who plays on it now (its earlier list is replaced). */
    /** {@code first}: the first since this server started, which marks its start (claims older than it are void). */
    void heartbeat(String nodeId, String displayName, String address, double tps, List<PlayerRow> players,
        boolean first) throws SQLException {
        Connection c = connection();
        try (PreparedStatement p = c.prepareStatement(
            "INSERT INTO cluster_nodes (node_id, display_name, address, online_players, tps, started_at, last_seen, stopped) "
                + "VALUES (?, ?, ?, ?, ?, NOW(3), NOW(3), FALSE) ON DUPLICATE KEY UPDATE "
                + "display_name = VALUES(display_name), address = VALUES(address), "
                + "online_players = VALUES(online_players), tps = VALUES(tps), "
                + "started_at = IF(? OR stopped, NOW(3), started_at), last_seen = NOW(3), stopped = FALSE")) {
            p.setString(1, nodeId);
            p.setString(2, displayName);
            p.setString(3, address);
            p.setInt(4, players.size());
            p.setDouble(5, tps);
            p.setBoolean(6, first);
            p.executeUpdate();
        }
        c.setAutoCommit(false);
        try {
            try (PreparedStatement p = c.prepareStatement("DELETE FROM cluster_players WHERE node_id = ?")) {
                p.setString(1, nodeId);
                p.executeUpdate();
            }
            if (!players.isEmpty()) {
                // A player seen here last is here now: a row left by another server is taken over.
                try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO cluster_players (uuid, name, node_id, display, updated_at) VALUES (?, ?, ?, ?, NOW(3)) "
                        + "ON DUPLICATE KEY UPDATE name = VALUES(name), node_id = VALUES(node_id), "
                        + "display = VALUES(display), updated_at = NOW(3)")) {
                    for (PlayerRow player : players) {
                        p.setString(1, player.uuid);
                        p.setString(2, player.name);
                        p.setString(3, nodeId);
                        p.setString(
                            4,
                            player.display == null || player.display.length() > 2048 ? null : player.display);
                        p.addBatch();
                    }
                    p.executeBatch();
                }
                // Where and when each was seen last, for /seen and /tpl once he is gone.
                try (PreparedStatement p = c.prepareStatement(SEEN_UPSERT)) {
                    for (PlayerRow player : players) {
                        bindSeen(p, player, nodeId);
                        p.addBatch();
                    }
                    p.executeBatch();
                }
            }
            c.commit();
        } catch (SQLException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(true);
        }
    }

    int refreshCapacity(String nodeId, int capacity, int timeout) throws SQLException {
        try (PreparedStatement p = connection()
            .prepareStatement("UPDATE cluster_nodes SET max_players = ? WHERE node_id = ?")) {
            p.setInt(1, capacity);
            p.setString(2, nodeId);
            p.executeUpdate();
        }
        try (PreparedStatement p = connection().prepareStatement(
            "SELECT COALESCE(SUM(max_players), 0) FROM cluster_nodes WHERE node_id <> ? AND NOT stopped "
                + "AND last_seen > NOW(3) - INTERVAL ? SECOND")) {
            p.setString(1, nodeId);
            p.setInt(2, timeout);
            try (ResultSet r = p.executeQuery()) {
                r.next();
                return (int) Math.min(Integer.MAX_VALUE, r.getLong(1));
            }
        }
    }

    private static final String SEEN_UPSERT = "INSERT INTO cluster_seen (uuid, name, node_id, last_seen, dim, x, y, z) "
        + "VALUES (?, ?, ?, NOW(3), ?, ?, ?, ?) ON DUPLICATE KEY UPDATE name = VALUES(name), node_id = VALUES(node_id), "
        + "last_seen = NOW(3), dim = VALUES(dim), x = VALUES(x), y = VALUES(y), z = VALUES(z)";

    private static void bindSeen(PreparedStatement p, PlayerRow player, String nodeId) throws SQLException {
        p.setString(1, player.uuid);
        p.setString(2, player.name);
        p.setString(3, nodeId);
        p.setInt(4, player.dim);
        p.setDouble(5, player.x);
        p.setDouble(6, player.y);
        p.setDouble(7, player.z);
    }

    /** A player leaving this server: where he stood, so /tpl finds the spot while he is away. */
    void leftAt(String nodeId, PlayerRow player) throws SQLException {
        try (PreparedStatement p = connection().prepareStatement(SEEN_UPSERT)) {
            bindSeen(p, player, nodeId);
            p.executeUpdate();
        }
    }

    /** Background snapshot for /tpl completion, including players never seen on this node. */
    List<String> completionNames() throws SQLException {
        List<String> names = new ArrayList<>();
        try (
            PreparedStatement p = connection()
                .prepareStatement("SELECT DISTINCT name FROM cluster_seen WHERE dim IS NOT NULL");
            ResultSet r = p.executeQuery()) {
            while (r.next()) {
                names.add(r.getString(1));
            }
        }
        return names;
    }

    /** Where a player (by name) stood when last seen on any server, or null when never or the spot is unknown. */
    LastPlace lastPlace(String name, int timeoutSeconds) throws SQLException {
        try (PreparedStatement p = connection().prepareStatement(
            "SELECT s.name, s.uuid, s.node_id, COALESCE(n.display_name, s.node_id), "
                + "(n.node_id IS NOT NULL AND NOT n.stopped AND n.last_seen > NOW(3) - INTERVAL ? SECOND), "
                + "s.dim, s.x, s.y, s.z FROM cluster_seen s LEFT JOIN cluster_nodes n ON n.node_id = s.node_id "
                + "WHERE s.name = ? AND s.dim IS NOT NULL ORDER BY s.last_seen DESC LIMIT 1")) {
            p.setInt(1, timeoutSeconds);
            p.setString(2, clip(name, 32));
            try (ResultSet r = p.executeQuery()) {
                return r.next()
                    ? new LastPlace(
                        r.getString(1),
                        r.getString(2),
                        r.getString(3),
                        r.getString(4),
                        r.getBoolean(5),
                        r.getInt(6),
                        r.getDouble(7),
                        r.getDouble(8),
                        r.getDouble(9))
                    : null;
            }
        }
    }

    /** This server going down: its players leave the list, and it shows as stopped at once. */
    void stopped(String nodeId) throws SQLException {
        Connection c = connection();
        try (PreparedStatement p = c.prepareStatement("DELETE FROM cluster_players WHERE node_id = ?")) {
            p.setString(1, nodeId);
            p.executeUpdate();
        }
        try (PreparedStatement p = c.prepareStatement("UPDATE cluster_nodes SET stopped = TRUE WHERE node_id = ?")) {
            p.setString(1, nodeId);
            p.executeUpdate();
        }
    }

    /** The players of the other servers that are alive. */
    List<RemotePlayer> remotePlayers(String nodeId, int timeoutSeconds) throws SQLException {
        List<RemotePlayer> result = new ArrayList<>();
        try (PreparedStatement p = connection().prepareStatement(
            "SELECT p.name, p.node_id, n.display_name, p.display FROM cluster_players p "
                + "JOIN cluster_nodes n ON n.node_id = p.node_id "
                + "WHERE p.node_id <> ? AND NOT n.stopped AND n.last_seen > NOW(3) - INTERVAL ? SECOND")) {
            p.setString(1, nodeId);
            p.setInt(2, timeoutSeconds);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    result.add(new RemotePlayer(r.getString(1), r.getString(2), r.getString(3), r.getString(4)));
                }
            }
        }
        return result;
    }

    /** The newest chat line: where a server that just started begins to read. */
    long lastChatId() throws SQLException {
        try (Statement s = connection().createStatement();
            ResultSet r = s.executeQuery("SELECT COALESCE(MAX(id), 0) FROM cluster_chat")) {
            r.next();
            return r.getLong(1);
        }
    }

    void publishChat(String nodeId, String kind, String sender, String senderFormatted, String text, String target)
        throws SQLException {
        publishChat(nodeId, kind, sender, senderFormatted, text, target, null);
    }

    void publishChat(String nodeId, String kind, String sender, String senderFormatted, String text, String target,
        String senderEpoch) throws SQLException {
        publishChat(connection(), nodeId, kind, sender, senderFormatted, text, target, senderEpoch);
    }

    static void publishChat(Connection connection, String nodeId, String kind, String sender, String senderFormatted,
        String text, String target, String senderEpoch) throws SQLException {
        try (PreparedStatement p = connection.prepareStatement(
            "INSERT INTO cluster_chat (node_id, kind, sender, sender_formatted, text, target, sender_epoch) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            p.setString(1, nodeId);
            p.setString(2, kind);
            p.setString(3, clip(sender, 64));
            p.setString(4, clip(senderFormatted, 512));
            p.setString(5, clip(text, 4000));
            p.setString(6, target == null ? null : clip(target, 32));
            p.setString(7, senderEpoch == null ? null : clip(senderEpoch, 128));
            p.executeUpdate();
        }
    }

    GameProfile knownProfile(String key) throws SQLException {
        boolean byId;
        try {
            byId = UUID.fromString(key)
                .toString()
                .equalsIgnoreCase(key);
        } catch (IllegalArgumentException notUuid) {
            byId = false;
        }
        try (PreparedStatement p = connection().prepareStatement(
            "SELECT uuid, name FROM cluster_seen WHERE " + (byId ? "uuid = ?" : "name = ?") + " LIMIT 2")) {
            p.setString(1, key);
            try (ResultSet r = p.executeQuery()) {
                if (!r.next()) return null;
                GameProfile profile = new GameProfile(UUID.fromString(r.getString(1)), r.getString(2));
                String found = byId ? profile.getId()
                    .toString() : profile.getName();
                return !key.equalsIgnoreCase(found) || r.next() ? null : profile;
            }
        }
    }

    interface Transaction<T> {

        T run(Connection connection) throws SQLException;
    }

    <T> T transaction(Transaction<T> action) throws SQLException {
        Connection c = connection();
        c.setAutoCommit(false);
        try {
            T value = action.run(c);
            c.commit();
            return value;
        } catch (SQLException | RuntimeException | Error failure) {
            try {
                c.rollback();
            } catch (SQLException rollback) {
                failure.addSuppressed(rollback);
                close();
            }
            throw failure;
        } finally {
            if (!c.isClosed()) c.setAutoCommit(true);
        }
    }

    /**
     * Chat lines after {@code afterId}, oldest first, with the display name of the server of each. Ids are handed out
     * before commit, so a line can show up after a higher one: the caller reads again from a little below its last id
     * and drops those it has already shown.
     */
    List<ChatRow> chatSince(String nodeId, long afterId, int limit) throws SQLException {
        List<ChatRow> result = new ArrayList<>();
        try (PreparedStatement p = connection().prepareStatement(
            "SELECT c.id, c.node_id, COALESCE(n.display_name, c.node_id), c.kind, c.sender, c.sender_formatted, "
                + "c.text, c.target, c.sender_epoch "
                + "FROM cluster_chat c LEFT JOIN cluster_nodes n ON n.node_id = c.node_id "
                + "WHERE c.id > ? ORDER BY c.id LIMIT ?")) {
            p.setLong(1, afterId);
            p.setInt(2, limit);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    result.add(
                        new ChatRow(
                            r.getLong(1),
                            r.getString(2),
                            r.getString(3),
                            r.getString(4),
                            r.getString(5),
                            r.getString(6),
                            r.getString(7),
                            r.getString(8),
                            r.getString(9),
                            nodeId.equals(r.getString(2))));
                }
            }
        }
        return result;
    }

    void pruneChat(int keepMinutes) throws SQLException {
        try (PreparedStatement p = connection()
            .prepareStatement("DELETE FROM cluster_chat WHERE created_at < NOW(3) - INTERVAL ? MINUTE")) {
            p.setInt(1, keepMinutes);
            p.executeUpdate();
        }
    }

    /**
     * The home server of a player. When he has none yet and {@code assignTo} is set, it becomes his home: the first
     * server that may be home and that he played on. Null when he has none and none was given.
     */
    String home(String uuid, String name, String assignTo) throws SQLException {
        Connection c = connection();
        if (assignTo != null) {
            try (PreparedStatement p = c.prepareStatement(
                "INSERT IGNORE INTO cluster_homes (uuid, name, node_id, updated_at) VALUES (?, ?, ?, NOW(3))")) {
                p.setString(1, uuid);
                p.setString(2, clip(name, 32));
                p.setString(3, assignTo);
                p.executeUpdate();
            }
        }
        try (PreparedStatement p = c.prepareStatement("SELECT node_id FROM cluster_homes WHERE uuid = ?")) {
            p.setString(1, uuid);
            try (ResultSet r = p.executeQuery()) {
                return r.next() ? r.getString(1) : null;
            }
        }
    }

    /** Sets the home server of a player (by name, as last seen), returning his uuid, or null when never seen. */
    String setHome(String name, String nodeId) throws SQLException {
        Connection c = connection();
        String uuid = null;
        try (PreparedStatement p = c.prepareStatement(
            "SELECT uuid FROM cluster_homes WHERE name = ? UNION SELECT uuid FROM cluster_players WHERE name = ? LIMIT 1")) {
            p.setString(1, name);
            p.setString(2, name);
            try (ResultSet r = p.executeQuery()) {
                if (r.next()) {
                    uuid = r.getString(1);
                }
            }
        }
        if (uuid == null) {
            return null;
        }
        try (PreparedStatement p = c.prepareStatement(
            "INSERT INTO cluster_homes (uuid, name, node_id, updated_at) VALUES (?, ?, ?, NOW(3)) "
                + "ON DUPLICATE KEY UPDATE node_id = VALUES(node_id), updated_at = NOW(3)")) {
            p.setString(1, uuid);
            p.setString(2, clip(name, 32));
            p.setString(3, nodeId);
            p.executeUpdate();
        }
        return uuid;
    }

    /** All servers of the network, alive or not, by id. */
    List<NodeRow> nodes(int timeoutSeconds) throws SQLException {
        List<NodeRow> result = new ArrayList<>();
        try (PreparedStatement p = connection().prepareStatement(
            "SELECT node_id, display_name, address, online_players, tps, "
                + "(NOT stopped AND last_seen > NOW(3) - INTERVAL ? SECOND), max_players FROM cluster_nodes ORDER BY node_id")) {
            p.setInt(1, timeoutSeconds);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    result.add(
                        new NodeRow(
                            r.getString(1),
                            r.getString(2),
                            r.getString(3),
                            r.getInt(4),
                            r.getDouble(5),
                            r.getBoolean(6),
                            r.getInt(7)));
                }
            }
        }
        return result;
    }

    /** A player is being sent to {@code nodeId} by the network (not joining from the launcher). */
    void markMove(String uuid, String nodeId) throws SQLException {
        try (PreparedStatement p = connection().prepareStatement(
            "INSERT INTO cluster_moves (uuid, node_id, created_at) VALUES (?, ?, NOW(3)) "
                + "ON DUPLICATE KEY UPDATE node_id = VALUES(node_id), created_at = NOW(3)")) {
            p.setString(1, uuid);
            p.setString(2, nodeId);
            p.executeUpdate();
        }
    }

    /** Whether the player was sent to {@code nodeId} in the last {@code seconds}; the mark is used up. */
    boolean takeMove(String uuid, String nodeId, int seconds) throws SQLException {
        boolean moved;
        try (PreparedStatement p = connection().prepareStatement(
            "SELECT 1 FROM cluster_moves WHERE uuid = ? AND node_id = ? AND created_at > NOW(3) - INTERVAL ? SECOND")) {
            p.setString(1, uuid);
            p.setString(2, nodeId);
            p.setInt(3, seconds);
            try (ResultSet r = p.executeQuery()) {
                moved = r.next();
            }
        }
        try (PreparedStatement p = connection().prepareStatement("DELETE FROM cluster_moves WHERE uuid = ?")) {
            p.setString(1, uuid);
            p.executeUpdate();
        }
        return moved;
    }

    /** A player sent to the hub before {@code nodeId} restarts: he goes back there once it is up again. */
    void setReturn(String uuid, String name, String nodeId) throws SQLException {
        try (PreparedStatement p = connection().prepareStatement(
            "INSERT INTO cluster_returns (uuid, name, node_id, created_at) VALUES (?, ?, ?, NOW(3)) "
                + "ON DUPLICATE KEY UPDATE name = VALUES(name), node_id = VALUES(node_id), created_at = NOW(3)")) {
            p.setString(1, uuid);
            p.setString(2, clip(name, 32));
            p.setString(3, nodeId);
            p.executeUpdate();
        }
    }

    /** The player has come to a server other than the hub: nothing to go back to any more. */
    void clearReturn(String uuid) throws SQLException {
        try (PreparedStatement p = connection().prepareStatement("DELETE FROM cluster_returns WHERE uuid = ?")) {
            p.setString(1, uuid);
            p.executeUpdate();
        }
    }

    /** The restart of {@code nodeId} was called off: who waits for it may go back to the run still going. */
    void releaseReturns(String nodeId) throws SQLException {
        try (PreparedStatement p = connection().prepareStatement(
            "UPDATE cluster_returns r JOIN cluster_nodes n ON n.node_id = r.node_id "
                + "SET r.created_at = n.started_at - INTERVAL 1 SECOND WHERE r.node_id = ?")) {
            p.setString(1, nodeId);
            p.executeUpdate();
        }
    }

    /** Returns nobody came for: the player went elsewhere, or his server never came back. */
    void pruneReturns(int keepHours) throws SQLException {
        try (PreparedStatement p = connection()
            .prepareStatement("DELETE FROM cluster_returns WHERE created_at < NOW(3) - INTERVAL ? HOUR")) {
            p.setInt(1, keepHours);
            p.executeUpdate();
        }
    }

    /** Where and how long ago a player (by name) was last seen on any server, or null when never. */
    SeenRow seen(String name) throws SQLException {
        try (PreparedStatement p = connection().prepareStatement(
            "SELECT s.name, s.node_id, COALESCE(n.display_name, s.node_id), "
                + "TIMESTAMPDIFF(SECOND, s.last_seen, NOW(3)) FROM cluster_seen s "
                + "LEFT JOIN cluster_nodes n ON n.node_id = s.node_id WHERE s.name = ? ORDER BY s.last_seen DESC LIMIT 1")) {
            p.setString(1, clip(name, 32));
            try (ResultSet r = p.executeQuery()) {
                return r.next() ? new SeenRow(r.getString(1), r.getString(2), r.getString(3), r.getLong(4)) : null;
            }
        }
    }

    /** A player is to appear at this place when he next joins {@code nodeId} (accepted /tpa from another server). */
    void setArrival(String uuid, String nodeId, int dim, double x, double y, double z) throws SQLException {
        try (PreparedStatement p = connection().prepareStatement(
            "INSERT INTO cluster_arrivals (uuid, node_id, dim, x, y, z, created_at) VALUES (?, ?, ?, ?, ?, ?, NOW(3)) "
                + "ON DUPLICATE KEY UPDATE node_id = VALUES(node_id), dim = VALUES(dim), x = VALUES(x), y = VALUES(y), "
                + "z = VALUES(z), created_at = NOW(3)")) {
            p.setString(1, uuid);
            p.setString(2, nodeId);
            p.setInt(3, dim);
            p.setDouble(4, x);
            p.setDouble(5, y);
            p.setDouble(6, z);
            p.executeUpdate();
        }
    }

    /**
     * Takes the place a player who just joined {@code nodeId} is to appear at, if one was set for this server in the
     * last {@code maxAgeSeconds}. Null when none.
     */
    double[] takeArrival(String uuid, String nodeId, int maxAgeSeconds) throws SQLException {
        Connection c = connection();
        double[] result = null;
        try (PreparedStatement p = c.prepareStatement(
            "SELECT dim, x, y, z FROM cluster_arrivals WHERE uuid = ? AND node_id = ? "
                + "AND created_at > NOW(3) - INTERVAL ? SECOND")) {
            p.setString(1, uuid);
            p.setString(2, nodeId);
            p.setInt(3, maxAgeSeconds);
            try (ResultSet r = p.executeQuery()) {
                if (r.next()) {
                    result = new double[] { r.getInt(1), r.getDouble(2), r.getDouble(3), r.getDouble(4) };
                }
            }
        }
        try (PreparedStatement p = c.prepareStatement("DELETE FROM cluster_arrivals WHERE uuid = ?")) {
            p.setString(1, uuid);
            p.executeUpdate();
        }
        return result;
    }

    static final class SeenRow {

        final String name, nodeId, nodeName;
        final long secondsAgo;

        SeenRow(String name, String nodeId, String nodeName, long secondsAgo) {
            this.name = name;
            this.nodeId = nodeId;
            this.nodeName = nodeName;
            this.secondsAgo = secondsAgo;
        }
    }

    /**
     * Where these players are to go back to. Ready: the server is up, was started after they left (not still the run
     * that sent them away, finishing its backup) and has run for {@code delaySeconds}.
     */
    List<ReturnRow> returns(List<String> uuids, int timeoutSeconds, int delaySeconds) throws SQLException {
        List<ReturnRow> result = new ArrayList<>();
        if (uuids.isEmpty()) {
            return result;
        }
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < uuids.size(); i++) {
            in.append(i == 0 ? "?" : ", ?");
        }
        try (PreparedStatement p = connection().prepareStatement(
            "SELECT r.uuid, r.node_id, COALESCE(n.display_name, r.node_id), COALESCE(n.address, ''), "
                + "(n.node_id IS NOT NULL AND NOT n.stopped AND n.last_seen > NOW(3) - INTERVAL ? SECOND "
                + "AND n.started_at > r.created_at AND n.started_at <= NOW(3) - INTERVAL ? SECOND) "
                + "FROM cluster_returns r LEFT JOIN cluster_nodes n ON n.node_id = r.node_id "
                + "WHERE r.uuid IN ("
                + in
                + ")")) {
            p.setInt(1, timeoutSeconds);
            p.setInt(2, delaySeconds);
            for (int i = 0; i < uuids.size(); i++) {
                p.setString(3 + i, uuids.get(i));
            }
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    result.add(
                        new ReturnRow(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getBoolean(5)));
                }
            }
        }
        return result;
    }

    static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() > max ? text.substring(0, max) : text;
    }

    static final class PlayerRow {

        final String uuid, name;
        /** The tab name as chat component JSON, or null. */
        final String display;
        final int dim;
        final double x, y, z;

        PlayerRow(String uuid, String name, String display, int dim, double x, double y, double z) {
            this.uuid = uuid;
            this.name = name;
            this.display = display;
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    static final class LastPlace {

        final String name, uuid, nodeId, nodeName;
        final boolean online;
        final int dim;
        final double x, y, z;

        LastPlace(String name, String uuid, String nodeId, String nodeName, boolean online, int dim, double x, double y,
            double z) {
            this.name = name;
            this.uuid = uuid;
            this.nodeId = nodeId;
            this.nodeName = nodeName;
            this.online = online;
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    static final class NodeRow {

        final String id, name, address;
        final int players;
        final int capacity;
        final double tps;
        final boolean online;

        NodeRow(String id, String name, String address, int players, double tps, boolean online) {
            this(id, name, address, players, tps, online, 0);
        }

        NodeRow(String id, String name, String address, int players, double tps, boolean online, int capacity) {
            this.id = id;
            this.name = name;
            this.address = address;
            this.players = players;
            this.capacity = capacity;
            this.tps = tps;
            this.online = online;
        }
    }

    static final class ReturnRow {

        final String uuid, nodeId, nodeName, address;
        final boolean ready;

        ReturnRow(String uuid, String nodeId, String nodeName, String address, boolean ready) {
            this.uuid = uuid;
            this.nodeId = nodeId;
            this.nodeName = nodeName;
            this.address = address;
            this.ready = ready;
        }

    }

    static final class RemotePlayer {

        final String name, nodeId, nodeName;
        /** The tab name as chat component JSON, or null. */
        final String display;

        RemotePlayer(String name, String nodeId, String nodeName, String display) {
            this.name = name;
            this.nodeId = nodeId;
            this.nodeName = nodeName;
            this.display = display;
        }
    }

    static final class ChatRow {

        final long id;
        final String nodeId, nodeName, kind, sender, senderFormatted, text;
        /** Who a private message is for; null for global chat. */
        final String target;
        /** Plain epoch label captured on the source server when sent; null for old writers or unknown epochs. */
        final String senderEpoch;
        /** Written by this server: only moves the read position on. */
        final boolean own;

        ChatRow(long id, String nodeId, String nodeName, String kind, String sender, String senderFormatted,
            String text, String target, boolean own) {
            this(id, nodeId, nodeName, kind, sender, senderFormatted, text, target, null, own);
        }

        ChatRow(long id, String nodeId, String nodeName, String kind, String sender, String senderFormatted,
            String text, String target, String senderEpoch, boolean own) {
            this.id = id;
            this.target = target;
            this.nodeId = nodeId;
            this.nodeName = nodeName;
            this.kind = kind;
            this.sender = sender;
            this.senderFormatted = senderFormatted;
            this.text = text;
            this.senderEpoch = senderEpoch;
            this.own = own;
        }
    }
}
