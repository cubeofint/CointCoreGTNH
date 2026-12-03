package coint.cluster;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.github.bsideup.jabel.Desugar;

/** Short-lived messages. Only the server that owns the inventory claims and executes a request. */
final class InventoryStore {

    static final int TIMEOUT_SECONDS = 12;
    private static final int WAITING = 0;
    // Older builds only claim state 0 and would otherwise read a modded section as the main inventory.
    private static final int WAITING_MODDED = 3;
    private static final int WAITING_BACKPACK = 4;

    private InventoryStore() {}

    @Desugar
    record Edit(UUID revision, int from, int to, boolean half) {}

    @Desugar
    record Request(UUID id, String destination, UUID view, UUID actor, UUID target, String targetName,
        InventorySection section, Edit edit) {}

    @Desugar
    record Incoming(Request request, long deadline) {}

    @Desugar
    record Reply(UUID id, UUID revision, byte[] slots, String message) {}

    @Desugar
    record Batch(List<Incoming> requests, List<Reply> replies) {}

    static void createTable(Statement s) throws SQLException {
        s.executeUpdate(
            "CREATE TABLE IF NOT EXISTS cluster_inventory_requests ("
                + "id CHAR(36) NOT NULL PRIMARY KEY, origin VARCHAR(64) NOT NULL, "
                + "destination VARCHAR(64) NOT NULL, view_id CHAR(36) NOT NULL, actor CHAR(36) NOT NULL, "
                + "target CHAR(36) NOT NULL, ender BOOLEAN NOT NULL, revision CHAR(36), "
                + "slot_from INT NOT NULL, slot_to INT NOT NULL, half BOOLEAN NOT NULL, "
                + "state TINYINT NOT NULL DEFAULT 0, slots MEDIUMBLOB, message VARCHAR(255), "
                + "created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                + "INDEX (destination, state, created_at), INDEX (origin, state, created_at), INDEX (created_at)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
    }

    static void addSections(Statement s) throws SQLException {
        try {
            s.executeUpdate(
                "ALTER TABLE cluster_inventory_requests ADD COLUMN section TINYINT NULL, "
                    + "ADD COLUMN target_name VARCHAR(32) NULL");
        } catch (SQLException e) {
            if (e.getErrorCode() != 1060) throw e; // Another node updated the shared schema first.
        }
    }

    static void enqueue(ClusterDatabase db, String origin, Request request) throws SQLException {
        try (PreparedStatement p = db.connection()
            .prepareStatement(
                "INSERT INTO cluster_inventory_requests "
                    + "(id, origin, destination, view_id, actor, target, ender, revision, slot_from, slot_to, half, "
                    + "section, state, target_name) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            Edit edit = request.edit();
            p.setString(
                1,
                request.id()
                    .toString());
            p.setString(2, origin);
            p.setString(3, request.destination());
            p.setString(
                4,
                request.view()
                    .toString());
            p.setString(
                5,
                request.actor()
                    .toString());
            p.setString(
                6,
                request.target()
                    .toString());
            p.setBoolean(7, request.section() == InventorySection.ENDER);
            p.setString(
                8,
                edit == null ? null
                    : edit.revision()
                        .toString());
            p.setInt(9, edit == null ? -1 : edit.from());
            p.setInt(10, edit == null ? -1 : edit.to());
            p.setBoolean(11, edit != null && edit.half());
            p.setInt(12, request.section().id);
            p.setInt(
                13,
                request.section().id >= InventorySection.PERSONAL_BACKPACK.id ? WAITING_BACKPACK
                    : request.section()
                        .modded() ? WAITING_MODDED : WAITING);
            p.setString(14, request.targetName());
            p.executeUpdate();
        }
    }

    static Batch poll(ClusterDatabase db, String node, boolean awaitingReply) throws SQLException {
        Connection c = db.connection();
        List<Incoming> pending = new ArrayList<>();
        long polledAt = System.nanoTime();
        try (PreparedStatement p = c.prepareStatement(
            "SELECT id, view_id, actor, target, ender, revision, slot_from, slot_to, half, section, target_name, "
                + "TIMESTAMPDIFF(MICROSECOND, NOW(3), created_at + INTERVAL "
                + TIMEOUT_SECONDS
                + " SECOND) "
                + "FROM cluster_inventory_requests WHERE destination = ? AND state IN (0, 3, 4) "
                + "AND created_at > NOW(3) - INTERVAL "
                + TIMEOUT_SECONDS
                + " SECOND ORDER BY created_at LIMIT 8")) {
            p.setString(1, node);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    UUID revision = uuid(r, 6);
                    Edit edit = revision == null ? null : new Edit(revision, r.getInt(7), r.getInt(8), r.getBoolean(9));
                    int sectionId = r.getInt(10);
                    InventorySection section = r.wasNull()
                        ? (r.getBoolean(5) ? InventorySection.ENDER : InventorySection.MAIN)
                        : InventorySection.byId(sectionId);
                    Request request = new Request(
                        uuid(r, 1),
                        node,
                        uuid(r, 2),
                        uuid(r, 3),
                        uuid(r, 4),
                        r.getString(11),
                        section,
                        edit);
                    pending.add(new Incoming(request, polledAt + TimeUnit.MICROSECONDS.toNanos(r.getLong(12))));
                }
            }
        }
        List<Reply> replies = new ArrayList<>();
        if (awaitingReply) {
            try (PreparedStatement p = c.prepareStatement(
                "SELECT id, revision, slots, message FROM cluster_inventory_requests "
                    + "WHERE origin = ? AND state = 2 ORDER BY created_at LIMIT 32")) {
                p.setString(1, node);
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) replies.add(new Reply(uuid(r, 1), uuid(r, 2), r.getBytes(3), r.getString(4)));
                }
            }
        }
        if (!replies.isEmpty()) {
            try (PreparedStatement p = c
                .prepareStatement("DELETE FROM cluster_inventory_requests WHERE origin = ? AND id = ? AND state = 2")) {
                for (Reply reply : replies) {
                    p.setString(1, node);
                    p.setString(
                        2,
                        reply.id()
                            .toString());
                    p.addBatch();
                }
                p.executeBatch();
            }
        }
        List<Incoming> claimed = new ArrayList<>();
        if (!pending.isEmpty()) {
            try (PreparedStatement p = c.prepareStatement(
                "UPDATE cluster_inventory_requests SET state = 1 WHERE id = ? AND state IN (0, 3, 4) "
                    + "AND created_at > NOW(3) - INTERVAL "
                    + TIMEOUT_SECONDS
                    + " SECOND")) {
                for (Incoming incoming : pending) {
                    p.setString(
                        1,
                        incoming.request()
                            .id()
                            .toString());
                    if (p.executeUpdate() == 1) claimed.add(incoming);
                }
            }
        }
        return new Batch(claimed, replies);
    }

    static void finish(ClusterDatabase db, Reply reply) throws SQLException {
        try (PreparedStatement p = db.connection()
            .prepareStatement(
                "UPDATE cluster_inventory_requests SET state = 2, revision = ?, slots = ?, message = ? "
                    + "WHERE id = ? AND state = 1")) {
            p.setString(
                1,
                reply.revision() == null ? null
                    : reply.revision()
                        .toString());
            p.setBytes(2, reply.slots());
            p.setString(3, reply.message());
            p.setString(
                4,
                reply.id()
                    .toString());
            p.executeUpdate();
        }
    }

    static void prune(ClusterDatabase db) throws SQLException {
        try (Statement s = db.connection()
            .createStatement()) {
            s.executeUpdate("DELETE FROM cluster_inventory_requests WHERE created_at < NOW(3) - INTERVAL 2 MINUTE");
        }
    }

    private static UUID uuid(ResultSet r, int column) throws SQLException {
        String value = r.getString(column);
        return value == null ? null : UUID.fromString(value);
    }
}
