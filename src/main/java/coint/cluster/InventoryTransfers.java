package coint.cluster;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.item.ItemStack;

import coint.CointCore;
import coint.cluster.InventoryTransferStore.Batch;
import coint.cluster.InventoryTransferStore.Job;
import coint.cluster.InventoryTransferStore.Move;
import coint.cluster.InventoryTransferStore.Phase;
import coint.cluster.InventoryTransferStore.SlotRef;
import coint.trade.TradeItems;

/** Execute one side of a transfer on the server thread of its inventory owner. */
final class InventoryTransfers {

    private static final String CHANGED = "Содержимое слота изменилось. Обновите окно и выберите предмет снова.";
    private static final String NO_SPACE = "В выбранный слот предмет не помещается.";
    private static final String ABSENT = "На этой ноде раздел недоступен для игрока.";
    private static final String INCOMPATIBLE = "На ноде назначения не распознан предмет или содержимое рюкзака.";
    private static final Map<UUID, Phase> applying = new HashMap<>();
    private static final Map<UUID, Phase> warned = new HashMap<>();

    private InventoryTransfers() {}

    static Job start(Move move, PlayerInventoryAccess own) throws IOException {
        int slot = move.own()
            .slot();
        byte[] before = own.describe(slot);
        if (move.withdraw()) return new Job(move, Phase.CHECK_REMOTE, before, null, null, 0, "", false);
        int count = own.takeable(slot, move.half());
        if (count < 1) return null;
        byte[] payload = portableItem(move, own, slot);
        return new Job(move, Phase.CHECK_REMOTE, before, null, payload, count, "", false);
    }

    static void apply(Batch batch) {
        if (!ClusterService.isRunning()) return;
        for (Job job : batch.jobs()) apply(job);
        for (InventoryTransferStore.Reply reply : batch.replies()) ClusterInventories.transferReply(reply);
    }

    private static void apply(Job job) {
        if (System.nanoTime() >= job.deadline()) return;
        UUID id = job.move()
            .id();
        if (applying.putIfAbsent(id, job.phase()) != null) return;
        Job next;
        try {
            next = switch (job.phase()) {
                case CHECK_REMOTE -> checkRemote(job);
                case CHECK_OWN -> checkOwn(job);
                case TAKE -> take(job);
                case PUT -> put(job);
                case RETURN -> refund(job);
                case DONE -> job;
            };
        } catch (IOException | RuntimeException | LinkageError e) {
            if (warned.put(id, job.phase()) != job.phase())
                CointCore.LOG.warn("[InvView] Transfer {} paused at {}", id, job.phase(), e);
            next = job.phase() == Phase.CHECK_REMOTE || job.phase() == Phase.CHECK_OWN
                ? job.next(Phase.DONE, "Не удалось подготовить предмет или прочитать слот.")
                : job;
        }
        Job update = next;
        boolean queued = ClusterService.query(db -> {
            InventoryTransferStore.advance(db, job, update, update.phase() == job.phase());
            return null;
        }, ignored -> {
            applying.remove(id);
            if (update.phase() != job.phase()) warned.remove(id);
        }, error -> applying.remove(id));
        if (!queued) applying.remove(id);
    }

    private static Job checkRemote(Job job) throws IOException {
        Move move = job.move();
        SlotRef target = move.target();
        if (job.expired()) return job.next(Phase.DONE, CHANGED);
        PlayerInventoryAccess inventory = target.read();
        if (inventory == null) return job.next(Phase.DONE, ABSENT);
        if (!ClusterInventories.transferSnapshot(move, inventory)) return job.next(Phase.DONE, CHANGED);
        String blocked = PlayerInventoryAccess.writeBlock(target.player());
        if (blocked != null) return job.next(Phase.DONE, blocked);
        int slot = target.slot();
        byte[] before = inventory.describe(slot);
        if (move.withdraw()) {
            int count = inventory.takeable(slot, move.half());
            if (count <= 0) return job.next(Phase.DONE, "Этот предмет нельзя взять из слота.");
            return new Job(
                move,
                Phase.CHECK_OWN,
                job.ownBefore(),
                before,
                portableItem(move, inventory, slot),
                count,
                "",
                false);
        }
        return reserveDestination(job, inventory, slot, before);
    }

    private static Job checkOwn(Job job) throws IOException {
        SlotRef own = job.move()
            .own();
        if (job.expired()) return job.next(Phase.DONE, CHANGED);
        PlayerInventoryAccess inventory = own.read();
        if (inventory == null || !inventory.matches(own.slot(), job.ownBefore())) return job.next(Phase.DONE, CHANGED);
        String blocked = PlayerInventoryAccess.writeBlock(own.player());
        return blocked == null ? reserveDestination(job, inventory, own.slot(), job.targetBefore())
            : job.next(Phase.DONE, blocked);
    }

    private static Job reserveDestination(Job job, PlayerInventoryAccess inventory, int slot, byte[] targetBefore)
        throws IOException {
        ItemStack stack = incomingItem(job);
        if (stack == null) return job.next(Phase.DONE, INCOMPATIBLE);
        int count = Math.min(job.count(), inventory.space(slot, stack));
        if (count <= 0) return job.next(Phase.DONE, NO_SPACE);
        return new Job(job.move(), Phase.TAKE, job.ownBefore(), targetBefore, job.payload(), count, "", false);
    }

    private static Job take(Job job) throws IOException {
        SlotRef from = job.move()
            .source();
        String receipt = receipt(job);
        if (PlayerInventoryAccess.applied(from, job.sourceBefore(), receipt)) return job.next(Phase.PUT, "");
        PlayerInventoryAccess inventory = from.read();
        if (inventory != null && inventory.flushBackpackReceipt(receipt)) return job.next(Phase.PUT, "");
        if (job.expired() || inventory == null
            || !inventory.matches(from.slot(), job.sourceBefore())
            || inventory.takeable(from.slot(), false) < job.count()) return job.next(Phase.DONE, CHANGED);
        String blocked = PlayerInventoryAccess.writeBlock(from.player());
        if (blocked != null) return job.next(Phase.DONE, blocked);
        inventory.take(from.slot(), job.count(), receipt);
        return job.next(Phase.PUT, "");
    }

    private static Job put(Job job) throws IOException {
        SlotRef to = job.move()
            .destination();
        String receipt = receipt(job);
        if (PlayerInventoryAccess.applied(to, job.destinationBefore(), receipt)) return delivered(job);
        PlayerInventoryAccess inventory = to.read();
        if (inventory != null && inventory.flushBackpackReceipt(receipt)) return delivered(job);
        if (inventory == null || !inventory.matches(to.slot(), job.destinationBefore()))
            return job.next(Phase.RETURN, CHANGED);
        String blocked = PlayerInventoryAccess.writeBlock(to.player());
        if (blocked != null) return job.next(Phase.RETURN, blocked);
        ItemStack stack = incomingItem(job);
        if (stack == null) return job.next(Phase.RETURN, INCOMPATIBLE);
        if (inventory.space(to.slot(), stack) < job.count()) return job.next(Phase.RETURN, NO_SPACE);
        if (crossServer(job.move())) TradeItems.installBackpacks(job.payload());
        inventory.put(to.slot(), stack, job.count(), receipt);
        return delivered(job);
    }

    private static Job delivered(Job job) {
        return job.next(Phase.DONE, "Перенос завершён. Количество — " + job.count() + ".");
    }

    private static Job refund(Job job) throws IOException {
        SlotRef from = job.move()
            .source();
        if (PlayerInventoryAccess.writeBlock(from.player()) != null) return job;
        // A return always writes the same playerdata file, even if the original slot was in a separate mod save.
        SlotRef fallback = new SlotRef(from.player(), from.name(), InventorySection.MAIN, from.slot());
        PlayerInventoryAccess inventory = fallback.read();
        if (inventory == null) return job;
        String receipt = receipt(job);
        if (!PlayerInventoryAccess.applied(fallback, null, receipt)) {
            ItemStack stack = PlayerInventoryAccess.originalStack(job.sourceBefore());
            int selected = from.section() == InventorySection.MAIN && from.slot() < 36
                && inventory.space(from.slot(), stack) >= job.count() ? from.slot() : -1;
            for (int i = 0; selected < 0 && i < 36; i++) {
                if (inventory.space(i, stack) >= job.count()) selected = i;
            }
            if (selected < 0) return job;
            inventory.put(selected, stack, job.count(), receipt);
        }
        return job.next(Phase.DONE, job.message() + " Предмет возвращён в инвентарь владельца.");
    }

    private static byte[] portableItem(Move move, PlayerInventoryAccess inventory, int slot) throws IOException {
        return crossServer(move) ? TradeItems.write(Collections.singletonList(inventory.slots[slot].copyStack()))
            : inventory.describe(slot);
    }

    private static ItemStack incomingItem(Job job) throws IOException {
        if (!crossServer(job.move())) return PlayerInventoryAccess.originalStack(job.payload());
        List<ItemStack> stacks = TradeItems.read(job.payload());
        return stacks == null || stacks.size() != 1 ? null : stacks.get(0);
    }

    private static boolean crossServer(Move move) {
        return !move.origin()
            .equals(move.remote());
    }

    private static String receipt(Job job) {
        return job.move()
            .id() + "/"
            + job.phase()
                .name();
    }

    static void reset() {
        applying.clear();
        warned.clear();
    }
}
