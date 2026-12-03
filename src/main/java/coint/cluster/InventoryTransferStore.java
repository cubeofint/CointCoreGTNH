package coint.cluster;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.github.bsideup.jabel.Desugar;

/** Durable queue. The next node never receives an item until the source has saved its withdrawal receipt. */
final class InventoryTransferStore {

    enum Phase {
        CHECK_REMOTE,
        CHECK_OWN,
        TAKE,
        PUT,
        RETURN,
        DONE
    }

    @Desugar
    record SlotRef(UUID player, String name, InventorySection section, int slot) {

        PlayerInventoryAccess read() throws java.io.IOException {
            return PlayerInventoryAccess.read(player, name, section);
        }
    }

    @Desugar
    record Move(UUID id, String origin, String remote, UUID view, UUID revision, SlotRef own, SlotRef target,
        boolean withdraw, boolean half) {

        String runner(Phase phase) {
            return switch (phase) {
                case CHECK_REMOTE -> remote;
                case CHECK_OWN, DONE -> origin;
                case TAKE, RETURN -> withdraw ? remote : origin;
                case PUT -> withdraw ? origin : remote;
            };
        }

        SlotRef source() {
            return withdraw ? target : own;
        }

        SlotRef destination() {
            return withdraw ? own : target;
        }
    }

    @Desugar
    record Job(Move move, Phase phase, byte[] ownBefore, byte[] targetBefore, byte[] payload, int count, String message,
        boolean expired, long deadline) {

        Job(Move move, Phase phase, byte[] ownBefore, byte[] targetBefore, byte[] payload, int count, String message,
            boolean expired) {
            this(move, phase, ownBefore, targetBefore, payload, count, message, expired, Long.MAX_VALUE);
        }

        byte[] sourceBefore() {
            return move.withdraw ? targetBefore : ownBefore;
        }

        byte[] destinationBefore() {
            return move.withdraw ? ownBefore : targetBefore;
        }

        Job next(Phase next, String result) {
            return new Job(move, next, ownBefore, targetBefore, payload, count, result, expired);
        }

        Job leased(long deadline) {
            return new Job(move, phase, ownBefore, targetBefore, payload, count, message, expired, deadline);
        }
    }

    @Desugar
    record Reply(UUID id, UUID actor, String message) {}

    @Desugar
    record Batch(List<Job> jobs, List<Reply> replies) {}

    private static final String MAX_AGE = "30 SECOND";

    private InventoryTransferStore() {}

    static void createTable(Statement s) throws SQLException {
        s.executeUpdate(
            "CREATE TABLE IF NOT EXISTS cluster_inventory_transfers ("
                + "id CHAR(36) NOT NULL PRIMARY KEY, origin VARCHAR(64) NOT NULL, remote_node VARCHAR(64) NOT NULL, "
                + "runner VARCHAR(64) NOT NULL, view_id CHAR(36) NOT NULL, revision CHAR(36) NOT NULL, "
                + "actor CHAR(36) NOT NULL, actor_name VARCHAR(32) NOT NULL, own_section TINYINT NOT NULL, "
                + "own_slot INT NOT NULL, target CHAR(36) NOT NULL, target_name VARCHAR(32) NOT NULL, "
                + "target_section TINYINT NOT NULL, target_slot INT NOT NULL, withdraw BOOLEAN NOT NULL, "
                + "half BOOLEAN NOT NULL, own_before MEDIUMBLOB, target_before MEDIUMBLOB, payload MEDIUMBLOB, "
                + "amount INT NOT NULL, phase TINYINT NOT NULL DEFAULT 0, message VARCHAR(255) NOT NULL DEFAULT '', "
                + "active_actor CHAR(36) UNIQUE, notified BOOLEAN NOT NULL DEFAULT FALSE, "
                + "created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                + "ready_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                + "INDEX (runner, phase, ready_at), INDEX (origin, notified, phase), INDEX (phase, ready_at)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
    }

    static boolean enqueue(ClusterDatabase db, Job job) throws SQLException {
        Move move = job.move;
        try (PreparedStatement p = db.connection()
            .prepareStatement(
                "INSERT INTO cluster_inventory_transfers (id, origin, remote_node, runner, view_id, revision, "
                    + "actor, actor_name, own_section, own_slot, target, target_name, target_section, target_slot, "
                    + "withdraw, half, own_before, payload, amount, active_actor) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            p.setString(1, move.id.toString());
            p.setString(2, move.origin);
            p.setString(3, move.remote);
            p.setString(4, move.runner(job.phase));
            p.setString(5, move.view.toString());
            p.setString(6, move.revision.toString());
            bindSlot(p, 7, move.own);
            bindSlot(p, 11, move.target);
            p.setBoolean(15, move.withdraw);
            p.setBoolean(16, move.half);
            p.setBytes(17, job.ownBefore);
            p.setBytes(18, job.payload);
            p.setInt(19, job.count);
            p.setString(20, move.own.player.toString());
            return p.executeUpdate() == 1;
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062) return false;
            throw e;
        }
    }

    private static void bindSlot(PreparedStatement p, int start, SlotRef slot) throws SQLException {
        p.setString(start, slot.player.toString());
        p.setString(start + 1, slot.name);
        p.setInt(start + 2, slot.section.id);
        p.setInt(start + 3, slot.slot);
    }

    private static SlotRef readSlot(ResultSet r, int start) throws SQLException {
        return new SlotRef(
            uuid(r, start),
            r.getString(start + 1),
            InventorySection.byId(r.getInt(start + 2)),
            r.getInt(start + 3));
    }

    static Batch poll(ClusterDatabase db, String node) throws SQLException {
        expirePreflight(db, node);
        List<Job> jobs = new ArrayList<>();
        try (PreparedStatement p = db.connection()
            .prepareStatement(
                "SELECT id, origin, remote_node, view_id, revision, actor, actor_name, own_section, own_slot, "
                    + "target, target_name, target_section, target_slot, withdraw, half, phase, own_before, "
                    + "target_before, payload, amount, message, created_at < NOW(3) - INTERVAL "
                    + MAX_AGE
                    + " FROM cluster_inventory_transfers WHERE runner = ? AND phase < ? "
                    + "AND ready_at <= NOW(3) ORDER BY ready_at LIMIT 4")) {
            p.setString(1, node);
            p.setInt(2, Phase.DONE.ordinal());
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    Move move = new Move(
                        uuid(r, 1),
                        r.getString(2),
                        r.getString(3),
                        uuid(r, 4),
                        uuid(r, 5),
                        readSlot(r, 6),
                        readSlot(r, 10),
                        r.getBoolean(14),
                        r.getBoolean(15));
                    jobs.add(
                        new Job(
                            move,
                            Phase.values()[r.getInt(16)],
                            r.getBytes(17),
                            r.getBytes(18),
                            r.getBytes(19),
                            r.getInt(20),
                            r.getString(21),
                            r.getBoolean(22)));
                }
            }
        }
        List<Reply> replies = new ArrayList<>();
        try (PreparedStatement p = db.connection()
            .prepareStatement(
                "SELECT id, actor, message FROM cluster_inventory_transfers "
                    + "WHERE origin = ? AND phase = ? AND notified = FALSE ORDER BY ready_at LIMIT 16")) {
            p.setString(1, node);
            p.setInt(2, Phase.DONE.ordinal());
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) replies.add(new Reply(uuid(r, 1), uuid(r, 2), r.getString(3)));
            }
        }
        return new Batch(reserve(db, jobs), replies);
    }

    private static List<Job> reserve(ClusterDatabase db, List<Job> candidates) throws SQLException {
        if (candidates.isEmpty()) return candidates;
        List<Job> reserved = new ArrayList<>();
        // A second poll can run before the first result reaches the server thread. Lease each phase before dispatch.
        try (PreparedStatement p = db.connection()
            .prepareStatement(
                "UPDATE cluster_inventory_transfers SET ready_at = NOW(3) + INTERVAL 45 SECOND "
                    + "WHERE id = ? AND phase = ? AND ready_at <= NOW(3)")) {
            for (Job job : candidates) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
                p.setString(1, job.move.id.toString());
                p.setInt(2, job.phase.ordinal());
                if (p.executeUpdate() == 1) reserved.add(job.leased(deadline));
            }
        }
        return reserved;
    }

    private static void expirePreflight(ClusterDatabase db, String origin) throws SQLException {
        try (PreparedStatement p = db.connection()
            .prepareStatement(
                "UPDATE cluster_inventory_transfers SET phase = ?, ready_at = NOW(3), active_actor = NULL, "
                    + "message = ? WHERE origin = ? AND phase IN (0, 1) AND created_at < NOW(3) - INTERVAL "
                    + MAX_AGE)) {
            p.setInt(1, Phase.DONE.ordinal());
            p.setString(2, "Нода не подтвердила перенос. Проверьте версию CointCore и обновите окно.");
            p.setString(3, origin);
            p.executeUpdate();
        }
    }

    static void advance(ClusterDatabase db, Job before, Job after, boolean retry) throws SQLException {
        try (PreparedStatement p = db.connection()
            .prepareStatement(
                "UPDATE cluster_inventory_transfers SET phase = ?, runner = ?, target_before = ?, payload = ?, "
                    + "amount = ?, message = ?, ready_at = NOW(3) + INTERVAL ? SECOND, active_actor = ? "
                    + "WHERE id = ? AND phase = ?")) {
            p.setInt(1, after.phase.ordinal());
            p.setString(2, after.move.runner(after.phase));
            p.setBytes(3, after.targetBefore);
            p.setBytes(4, after.payload);
            p.setInt(5, after.count);
            p.setString(6, ClusterDatabase.clip(after.message, 255));
            p.setInt(7, retry ? 5 : 0);
            p.setString(8, after.phase == Phase.DONE ? null : after.move.own.player.toString());
            p.setString(9, before.move.id.toString());
            p.setInt(10, before.phase.ordinal());
            p.executeUpdate();
        }
    }

    static void notified(ClusterDatabase db, List<Reply> replies) throws SQLException {
        try (PreparedStatement p = db.connection()
            .prepareStatement("UPDATE cluster_inventory_transfers SET notified = TRUE WHERE id = ?")) {
            for (Reply reply : replies) {
                p.setString(1, reply.id.toString());
                p.addBatch();
            }
            p.executeBatch();
        }
    }

    static void prune(ClusterDatabase db) throws SQLException {
        try (Statement s = db.connection()
            .createStatement()) {
            s.executeUpdate(
                "DELETE FROM cluster_inventory_transfers WHERE phase = " + Phase.DONE.ordinal()
                    + " AND ready_at < NOW(3) - INTERVAL 7 DAY");
        }
    }

    private static UUID uuid(ResultSet r, int column) throws SQLException {
        return UUID.fromString(r.getString(column));
    }
}
