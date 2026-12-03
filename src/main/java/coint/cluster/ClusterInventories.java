package coint.cluster;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import net.minecraft.command.CommandException;
import net.minecraft.command.ICommand;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;

import com.github.bsideup.jabel.Desugar;
import com.mojang.authlib.GameProfile;

import coint.CointConfig;
import coint.CointCore;
import coint.cluster.InventoryTransferStore.Move;
import coint.cluster.InventoryTransferStore.SlotRef;
import coint.player.PlayerLookup;
import coint.supply.SupplyServerTasks;
import serverutils.lib.data.ForgePlayer;

/** GUI state lives on the moderator's server. An inventory revision is issued only by its owning server. */
public final class ClusterInventories {

    private static final long VIEW_TTL_MS = 5 * 60_000L;
    private static final long REPLY_TIMEOUT_MS = 32_000L;
    private static final Map<UUID, View> views = new ConcurrentHashMap<>();
    private static final Map<UUID, View> pending = new HashMap<>();
    private static final Map<UUID, OwnerView> previews = new HashMap<>();
    private static long nextExpiry;

    private ClusterInventories() {}

    public static boolean open(EntityPlayerMP actor, ICommand permission, String name) {
        if (!ClusterService.isRunning() || !InventoryNetwork.supports(actor)) return false;
        if (!permission.canCommandSenderUseCommand(actor) || ClusterHomes.isGuest(actor)) return true;
        View view = new View(actor, permission);
        View old = views.put(actor.getUniqueID(), view);
        if (old != null) remove(old);
        ForgePlayer local = PlayerLookup.exact(name);
        GameProfile known = local == null || local.isFake() ? null : local.profile;
        String node = ClusterService.nodeId();
        ClusterService.query(db -> {
            GameProfile target = known != null ? known : db.knownProfile(name);
            return target == null ? null : new OpenResult(target, db.nodes(CointConfig.cluster.nodeTimeoutSeconds));
        }, result -> {
            if (!active(view) || !canView(view)) {
                remove(view);
                return;
            }
            if (result == null) {
                failOpen(view, "Игрок " + name + " не найден в кластере.");
                return;
            }
            loadNodes(view, result, node);
            view.actor.closeScreen();
            view.opened = true;
            send(view, true, true, "Читаю инвентарь…", null);
            request(view, null);
        }, error -> failOpen(view, "Не удалось получить список серверов."));
        return true;
    }

    private static void loadNodes(View view, OpenResult result, String local) {
        view.target = result.target();
        List<ClusterDatabase.NodeRow> ordered = new ArrayList<>();
        for (ClusterDatabase.NodeRow row : result.nodes()) {
            if (!row.id.equals(local) && ordered.size() < InventoryNetwork.MAX_NODES - 1) ordered.add(row);
        }
        ordered.add(0, new ClusterDatabase.NodeRow(local, ClusterService.displayName(), "", 0, 0, true));
        String home = ClusterHomes.homeOf(view.target.getId());
        String online = ClusterService.remoteTabNode(view.target.getName());
        for (int i = 0; i < ordered.size(); i++) {
            ClusterDatabase.NodeRow row = ordered.get(i);
            view.destinations.add(row.id);
            String label = row.name.isEmpty() ? row.id : row.name;
            view.nodes.add(new InventoryNetwork.Node(label.substring(0, Math.min(32, label.length())), row.online));
            if (row.online && row.id.equals(online.isEmpty() ? home : online)) view.node = i;
        }
    }

    private static void failOpen(View view, String message) {
        if (active(view) && canView(view)) view.actor.addChatMessage(new ChatComponentText("§c" + message));
        remove(view);
    }

    /** Bound the number of tasks a packet sender can place onto the server thread. */
    static void receive(EntityPlayerMP player, InventoryNetwork.Action action) {
        View view = views.get(player.getUniqueID());
        if (view == null || view.actor != player
            || !view.id.equals(action.view)
            || !view.receiving.compareAndSet(false, true)) return;
        SupplyServerTasks.run(() -> {
            view.receiving.set(false);
            if (!active(view) || !canView(view)) {
                expire(view);
                return;
            }
            if (action.node == InventoryNetwork.CLOSE) {
                remove(view);
                return;
            }
            if (!view.opened || view.request != null || view.transfer != null) return;
            if (action.node == InventoryNetwork.NATIVE && view.node == 0) {
                openNative(view);
            } else if (action.node >= 0 && action.node < view.nodes.size()) {
                submit(view, action);
            }
        });
    }

    static void receiveOwn(EntityPlayerMP player, InventoryNetwork.OwnAction action) {
        View view = views.get(player.getUniqueID());
        if (view == null || view.actor != player
            || !view.id.equals(action.view)
            || !InventoryNetwork.supportsOwn(player)
            || !view.receiving.compareAndSet(false, true)) return;
        SupplyServerTasks.run(() -> {
            view.receiving.set(false);
            if (!active(view) || !canView(view)) {
                expire(view);
                return;
            }
            if (!view.opened || view.request != null || view.transfer != null) return;
            view.touched = System.currentTimeMillis();
            if (action.node == -1 && action.from == -1 && action.to == -1) {
                view.ownSection = action.section;
                sendOwn(view, "");
            } else {
                moveOwn(view, action);
            }
        });
    }

    private static void moveOwn(View view, InventoryNetwork.OwnAction action) {
        int boundary = InventoryNetwork.OWN_SLOTS;
        boolean fromOwn = action.from >= boundary, toOwn = action.to >= boundary;
        int from = fromOwn ? action.from - boundary : action.from;
        int to = toOwn ? action.to - boundary : action.to;
        if ((!fromOwn && !toOwn) || from < 0
            || from >= PlayerInventoryAccess.MAX_SLOTS
            || to < 0
            || to >= PlayerInventoryAccess.MAX_SLOTS
            || action.node != view.node
            || action.section != view.ownSection
            || action.target != view.section
            || !action.revision.equals(view.ownRevision)) {
            sendOwn(view, "Обновите инвентарь перед изменением.");
            return;
        }
        try {
            UUID actor = view.actor.getUniqueID();
            String name = view.actor.getCommandSenderName();
            PlayerInventoryAccess inventory = PlayerInventoryAccess.read(actor, name, view.ownSection);
            if (inventory == null || (fromOwn && !inventory.current(view.ownSnapshot, from))
                || (toOwn && !inventory.current(view.ownSnapshot, to))) {
                sendOwn(view, "Содержимое ваших слотов изменилось. Выберите предмет снова.");
                return;
            }
            String blocked = PlayerInventoryAccess.writeBlock(actor);
            if (blocked != null) {
                sendOwn(view, blocked);
                return;
            }
            boolean sameInventory = view.node == 0 && actor.equals(view.target.getId())
                && view.section == view.ownSection;
            if (fromOwn && toOwn || sameInventory) {
                if (sameInventory && fromOwn != toOwn) {
                    OwnerView target = previews.get(view.id);
                    if (target == null || !target.revision()
                        .equals(view.revision) || !inventory.current(target.snapshot(), fromOwn ? to : from)) {
                        sendOwn(view, "Обновите инвентарь перед изменением.");
                        return;
                    }
                }
                String result = from != to ? inventory.move(from, to, action.half) : "Выбран тот же слот.";
                if (sameInventory) refresh(view, result);
                else sendOwn(view, result);
                return;
            }
            if (view.revision == null || !view.nodes.get(view.node)
                .online()) {
                sendOwn(view, "Обновите инвентарь на выбранной ноде.");
                return;
            }
            SlotRef own = new SlotRef(actor, name, view.ownSection, fromOwn ? from : to);
            SlotRef target = new SlotRef(view.target.getId(), view.target.getName(), view.section, fromOwn ? to : from);
            Move move = new Move(
                UUID.randomUUID(),
                ClusterService.nodeId(),
                view.destinations.get(view.node),
                view.id,
                view.revision,
                own,
                target,
                toOwn,
                action.half);
            InventoryTransferStore.Job job = InventoryTransfers.start(move, inventory);
            if (job == null) {
                sendOwn(view, "Этот предмет нельзя взять из слота.");
                return;
            }
            view.transfer = move.id();
            boolean queued = ClusterService.query(
                db -> InventoryTransferStore.enqueue(db, job),
                accepted -> {
                    if (!accepted) submissionFailed(view, move.id(), "Предыдущий перенос ещё выполняется.");
                },
                error -> submissionFailed(view, move.id(), "Связь с кластером прервалась. Обновите инвентарь."));
            if (!queued) submissionFailed(view, move.id(), "Кластер недоступен.");
        } catch (IOException | RuntimeException | LinkageError e) {
            CointCore.LOG.warn("[InvView] Failed to open a transfer for {}", view.actor.getUniqueID(), e);
            sendOwn(view, "Не удалось прочитать или подготовить слот.");
        }
    }

    private static void submissionFailed(View view, UUID id, String message) {
        if (!id.equals(view.transfer)) return;
        view.transfer = null;
        if (active(view) && canView(view)) sendOwn(view, message);
    }

    static void transferReply(InventoryTransferStore.Reply result) {
        View view = views.get(result.actor());
        if (view != null && result.id()
            .equals(view.transfer)) {
            view.transfer = null;
            if (active(view) && canView(view)) refresh(view, result.message());
            return;
        }
        for (Object online : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            if (online instanceof EntityPlayerMP player && result.actor()
                .equals(player.getUniqueID())) {
                player.addChatMessage(new ChatComponentText("[Инвентарь] " + result.message()));
                return;
            }
        }
    }

    private static void refresh(View view, String message) {
        view.feedback = message;
        request(view, null);
    }

    static boolean transferSnapshot(Move move, PlayerInventoryAccess inventory) {
        OwnerView previous = previews.get(move.view());
        SlotRef target = move.target();
        return previous != null && previous.actor()
            .equals(
                move.own()
                    .player())
            && previous.target()
                .equals(target.player())
            && previous.section() == target.section()
            && previous.revision()
                .equals(move.revision())
            && inventory.current(previous.snapshot(), target.slot());
    }

    private static void openNative(View view) {
        String blocked = PlayerInventoryAccess.writeBlock(view.target.getId());
        if (blocked != null) {
            send(view, false, false, blocked, null);
            return;
        }
        try {
            view.permission.processCommand(
                view.actor,
                new String[] { view.target.getId()
                    .toString(), "local" });
            remove(view);
        } catch (CommandException e) {
            send(view, false, false, "Штатное окно недоступно для этого игрока на текущей ноде.", null);
        } catch (RuntimeException | LinkageError e) {
            CointCore.LOG.warn("[InvView] Failed to open the local inventory of {}", view.target.getId(), e);
            send(view, false, false, "Не удалось открыть штатное окно ServerUtilities.", null);
        }
    }

    private static void submit(View view, InventoryNetwork.Action action) {
        InventoryStore.Edit edit = null;
        if (action.from == -1 && action.to == -1) {
            view.node = action.node;
            view.section = action.section;
        } else {
            if (view.node != action.node || view.section != action.section
                || view.revision == null
                || !validSlots(action.from, action.to)) {
                send(view, false, false, "Обновите инвентарь перед изменением.", null);
                return;
            }
            edit = new InventoryStore.Edit(view.revision, action.from, action.to, action.half);
        }
        request(view, edit);
    }

    private static void request(View view, InventoryStore.Edit edit) {
        view.touched = System.currentTimeMillis();
        view.revision = null;
        String origin = ClusterService.nodeId();
        String destination = view.destinations.get(view.node);
        if (!view.nodes.get(view.node)
            .online()) {
            send(
                view,
                false,
                false,
                feedback(view, "Сервер сейчас недоступен. Откройте окно снова, когда он запустится."),
                null);
            return;
        }
        InventoryStore.Request request = new InventoryStore.Request(
            UUID.randomUUID(),
            destination,
            view.id,
            view.actor.getUniqueID(),
            view.target.getId(),
            view.target.getName(),
            view.section,
            edit);
        view.request = request.id();
        pending.put(request.id(), view);
        if (origin.equals(destination)) {
            reply(
                execute(
                    new InventoryStore.Incoming(
                        request,
                        System.nanoTime() + TimeUnit.SECONDS.toNanos(InventoryStore.TIMEOUT_SECONDS))));
            return;
        }
        boolean queued = ClusterService.query(db -> {
            InventoryStore.enqueue(db, origin, request);
            return null;
        }, ignored -> {}, error -> reply(failure(request.id(), "Связь с кластером прервалась. Обновите инвентарь.")));
        if (!queued) reply(failure(request.id(), "Кластер недоступен."));
    }

    static void apply(InventoryStore.Batch batch) {
        if (!ClusterService.isRunning()) return;
        for (InventoryStore.Reply result : batch.replies()) reply(result);
        for (InventoryStore.Incoming incoming : batch.requests()) {
            InventoryStore.Reply result = execute(incoming);
            ClusterService.query(db -> {
                InventoryStore.finish(db, result);
                return null;
            }, ignored -> {}, null);
        }
    }

    static boolean awaitingReply() {
        return !pending.isEmpty();
    }

    private static InventoryStore.Reply execute(InventoryStore.Incoming incoming) {
        InventoryStore.Request request = incoming.request();
        if (System.nanoTime() >= incoming.deadline())
            return failure(request.id(), "Срок запроса истёк. Обновите инвентарь.");
        try {
            PlayerInventoryAccess inventory = PlayerInventoryAccess
                .read(request.target(), request.targetName(), request.section());
            if (inventory == null) return failure(request.id(), "На этой ноде раздел недоступен для игрока.");
            String message = request.edit() == null ? "" : edit(incoming, inventory);
            byte[] slots = InventoryNetwork.preview(inventory);
            UUID revision = UUID.randomUUID();
            previews.put(
                request.view(),
                new OwnerView(
                    request.actor(),
                    request.target(),
                    request.section(),
                    revision,
                    inventory.snapshot(),
                    System.currentTimeMillis()));
            return new InventoryStore.Reply(request.id(), revision, slots, message);
        } catch (IOException | RuntimeException | LinkageError e) {
            CointCore.LOG.warn("[InvView] Failed to read or edit {} on {}", request.target(), request.destination(), e);
            return failure(request.id(), "Не удалось прочитать или сохранить инвентарь. Обновите окно.");
        }
    }

    private static String edit(InventoryStore.Incoming incoming, PlayerInventoryAccess inventory) throws IOException {
        InventoryStore.Request request = incoming.request();
        InventoryStore.Edit edit = request.edit();
        OwnerView previous = previews.get(request.view());
        if (previous == null || !previous.matches(request)
            || !validSlots(edit.from(), edit.to())
            || !inventory.slotAvailable(edit.from())
            || !inventory.slotAvailable(edit.to())
            || !inventory.current(previous.snapshot(), edit.from(), edit.to()))
            return "Содержимое слотов изменилось. Повторите действие по свежим данным.";
        String blocked = PlayerInventoryAccess.writeBlock(request.target());
        if (blocked != null) return blocked;
        if (System.nanoTime() >= incoming.deadline()) return "Срок запроса истёк. Повторите действие.";
        return inventory.move(edit.from(), edit.to(), edit.half());
    }

    private static boolean validSlots(int from, int to) {
        return from != to && from >= 0
            && to >= 0
            && from < PlayerInventoryAccess.MAX_SLOTS
            && to < PlayerInventoryAccess.MAX_SLOTS;
    }

    private static InventoryStore.Reply failure(UUID id, String message) {
        return new InventoryStore.Reply(id, null, null, message);
    }

    private static void reply(InventoryStore.Reply result) {
        View view = pending.remove(result.id());
        if (view == null) return;
        view.request = null;
        if (!active(view) || !canView(view)) return;
        view.revision = result.revision();
        send(view, false, false, feedback(view, result.message()), result.slots());
    }

    private static String feedback(View view, String message) {
        String result = view.feedback.isEmpty() ? message : view.feedback + (message.isEmpty() ? "" : " " + message);
        view.feedback = "";
        return result;
    }

    private static void send(View view, boolean open, boolean busy, String message, byte[] slots) {
        InventoryNetwork.send(
            view.actor,
            new InventoryNetwork.Update(
                view.id,
                open,
                busy,
                view.section,
                view.target.getName(),
                message,
                view.node,
                view.nodes,
                slots));
        if (!busy) sendOwn(view, "");
    }

    private static void sendOwn(View view, String message) {
        if (!InventoryNetwork.supportsOwn(view.actor)) return;
        view.ownRevision = UUID.randomUUID();
        view.ownSnapshot = null;
        byte[] slots = new byte[0];
        try {
            PlayerInventoryAccess inventory = PlayerInventoryAccess
                .read(view.actor.getUniqueID(), view.actor.getCommandSenderName(), view.ownSection);
            if (inventory != null) {
                slots = InventoryNetwork.preview(inventory);
                view.ownSnapshot = inventory.snapshot();
            }
        } catch (IOException | RuntimeException | LinkageError e) {
            CointCore.LOG.warn("[InvView] Failed to read the moderator's {}", view.ownSection, e);
            message = "Не удалось прочитать ваш инвентарь.";
        }
        InventoryNetwork.sendOwn(
            view.actor,
            new InventoryNetwork.OwnUpdate(view.id, view.ownRevision, view.ownSection, message, slots));
    }

    static void tick(long now) {
        if (now < nextExpiry) return;
        nextExpiry = now + 1000;
        for (View view : views.values()) {
            if (!active(view) || !canView(view) || now - view.touched > VIEW_TTL_MS) {
                expire(view);
            } else if (now - view.touched > REPLY_TIMEOUT_MS) {
                if (!view.opened) failOpen(view, "Список серверов не получен. Повторите /inv view.");
                else if (view.request != null) reply(
                    failure(
                        view.request,
                        view.section.modded() ? "Сервер не ответил. Проверьте версию CointCore на выбранной ноде."
                            : "Сервер не ответил. Нажмите «Обновить», чтобы проверить результат."));
            }
        }
        previews.values()
            .removeIf(preview -> now - preview.touched() > VIEW_TTL_MS);
    }

    private static void expire(View view) {
        if (active(view) && view.opened) {
            InventoryNetwork.Update update = new InventoryNetwork.Update(
                view.id,
                false,
                false,
                view.section,
                view.target.getName(),
                "Просмотр завершён. Откройте /inv view снова.",
                view.node,
                view.nodes,
                null);
            update.ended = true;
            InventoryNetwork.send(view.actor, update);
        }
        remove(view);
    }

    static void logout(EntityPlayerMP player) {
        View view = views.get(player.getUniqueID());
        if (view != null && view.actor == player) remove(view);
    }

    static void reset() {
        views.clear();
        pending.clear();
        previews.clear();
        InventoryTransfers.reset();
        nextExpiry = 0;
    }

    private static boolean active(View view) {
        return views.get(view.actor.getUniqueID()) == view && InventoryNetwork.supports(view.actor);
    }

    private static boolean canView(View view) {
        return view.permission.canCommandSenderUseCommand(view.actor) && !ClusterHomes.isGuest(view.actor);
    }

    private static void remove(View view) {
        views.remove(view.actor.getUniqueID(), view);
        previews.remove(view.id);
        dropRequest(view);
    }

    private static void dropRequest(View view) {
        if (view.request != null) pending.remove(view.request);
        view.request = null;
    }

    @Desugar
    private record OpenResult(GameProfile target, List<ClusterDatabase.NodeRow> nodes) {}

    @Desugar
    private record OwnerView(UUID actor, UUID target, InventorySection section, UUID revision,
        PlayerInventoryAccess.Snapshot snapshot, long touched) {

        boolean matches(InventoryStore.Request request) {
            return actor.equals(request.actor()) && target.equals(request.target())
                && section == request.section()
                && revision.equals(
                    request.edit()
                        .revision());
        }
    }

    private static final class View {

        final UUID id = UUID.randomUUID();
        final EntityPlayerMP actor;
        final ICommand permission;
        final AtomicBoolean receiving = new AtomicBoolean();
        final List<String> destinations = new ArrayList<>();
        final List<InventoryNetwork.Node> nodes = new ArrayList<>();
        GameProfile target;
        long touched = System.currentTimeMillis();
        UUID revision, request, ownRevision, transfer;
        int node;
        InventorySection section = InventorySection.MAIN;
        InventorySection ownSection = InventorySection.MAIN;
        PlayerInventoryAccess.Snapshot ownSnapshot;
        String feedback = "";
        boolean opened;

        View(EntityPlayerMP actor, ICommand permission) {
            this.actor = actor;
            this.permission = permission;
        }
    }
}
