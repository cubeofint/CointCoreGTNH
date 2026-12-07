package coint.cluster;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.network.rcon.RConConsoleSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;

import com.github.bsideup.jabel.Desugar;
import com.google.gson.JsonObject;

import coint.CointConfig;
import coint.CointCore;
import coint.supply.SupplyServerTasks;

/** RCON endpoint that changes only the authoritative offline save. */
public final class CommandSpawnTeleport extends CommandBase {

    private static final String RECEIPT = "coint_profile_spawn";

    public static String azLinkSpawnEndpoint() {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || !server.isServerRunning()) return null;
        if (CointConfig.cluster.enabled && !ClusterService.isRunning()) return null;
        String node = CointConfig.cluster.enabled ? ClusterService.nodeId() : CointConfig.cluster.nodeId;
        node = node.trim()
            .toLowerCase(Locale.ROOT);
        return "gtnh." + (node.isEmpty() ? "alpha" : node);
    }

    public static String azLinkSpawnTeleport(UUID player, UUID request, long expires) {
        boolean expiry = expired(expires);
        Result result = dispatch(player, request, expires, !expiry);
        if (!expiry && (result.state()
            .equals("online")
            || result.state()
                .equals("expired"))) {
            Result receipt = dispatch(player, request, expires, false);
            if (receipt.savedAt() > 0) result = receipt;
        }
        if (result.savedAt() > 0) return result.state() + ":" + result.savedAt();
        return expiry && result.state()
            .equals("absent") ? "expired" : result.state();
    }

    @Override
    public String getCommandName() {
        return "cointspawn";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "cointspawn gtnh <move|status> <uuid> <request> [expires]";
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        return sender instanceof RConConsoleSource;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (!canCommandSenderUseCommand(sender)) throw new CommandException("RCON only");
        boolean move = args.length == 5 && "move".equals(args[1]);
        boolean status = args.length == 4 && "status".equals(args[1]);
        if ((!move && !status) || !"gtnh".equals(args[0])) throw new CommandException(getCommandUsage(sender));
        UUID player, request;
        long expires;
        try {
            player = parseUuid(args[2]);
            request = parseUuid(args[3]);
            expires = move ? Long.parseLong(args[4]) : 0L;
        } catch (IllegalArgumentException error) {
            throw new CommandException("Invalid spawn request");
        }

        Result result = dispatch(player, request, expires, move);
        JsonObject payload = new JsonObject();
        payload.addProperty("api", 1);
        payload.addProperty("game", "gtnh");
        payload.addProperty("uuid", player.toString());
        payload.addProperty("request", request.toString());
        payload.addProperty("state", result.state());
        if (result.savedAt() > 0) payload.addProperty("saved_at", result.savedAt());
        sender.addChatMessage(new ChatComponentText("COINTSPAWN " + payload));
    }

    private static Result dispatch(UUID player, UUID request, long expires, boolean move) {
        if (!CointConfig.cluster.enabled) {
            return onServerThread(() -> apply(player, request, expires, move));
        }
        CompletableFuture<Result> response = new CompletableFuture<>();
        boolean submitted = ClusterService.query(
            db -> atHome(db.connection(), player, request, expires, move),
            response::complete,
            error -> response.complete(Result.of("unknown")));
        if (!submitted) return Result.of("busy");
        try {
            return response.get(2, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread()
                .interrupt();
            return Result.of("unknown");
        } catch (ExecutionException | TimeoutException error) {
            return Result.of("unknown");
        }
    }

    private static Result atHome(Connection connection, UUID player, UUID request, long expires, boolean move)
        throws SQLException {
        if (move && expired(expires)) return Result.of("expired");
        String uuid = player.toString();
        connection.setAutoCommit(false);
        try {
            PlayerResetStore.lockAccount(connection, uuid);
            try (PreparedStatement query = connection
                .prepareStatement("SELECT node_id FROM cluster_homes WHERE uuid = ? FOR UPDATE")) {
                query.setString(1, uuid);
                try (ResultSet home = query.executeQuery()) {
                    if (!home.next() || !ClusterService.nodeId()
                        .equalsIgnoreCase(home.getString(1))) {
                        return Result.of(move ? "wrong_node" : "unknown");
                    }
                }
            }
            if (move && exists(
                connection,
                "SELECT 1 FROM cluster_login_sessions WHERE uuid = ? AND expires_at > NOW(3)",
                uuid)) return Result.of("online");

            if (move && (exists(
                connection,
                "SELECT 1 FROM cluster_player_resets WHERE uuid = ? AND state NOT IN ('DONE','CANCELLED')",
                uuid)
                || exists(
                    connection,
                    "SELECT 1 FROM cluster_arrivals WHERE uuid = ? AND created_at > NOW(3) - INTERVAL 120 SECOND",
                    uuid)))
                return Result.of("busy");

            // Hold the same account row as admission until the game thread finishes touching the file.
            return onServerThread(() -> apply(player, request, expires, move));
        } finally {
            connection.rollback();
            connection.setAutoCommit(true);
        }
    }

    private static boolean exists(Connection connection, String sql, String uuid) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, uuid);
            try (ResultSet result = query.executeQuery()) {
                return result.next();
            }
        }
    }

    private static Result onServerThread(Supplier<Result> action) {
        AtomicBoolean claimed = new AtomicBoolean();
        CompletableFuture<Result> result = new CompletableFuture<>();
        SupplyServerTasks.run(() -> {
            if (!claimed.compareAndSet(false, true)) return;
            try {
                result.complete(action.get());
            } catch (RuntimeException | LinkageError failure) {
                result.completeExceptionally(failure);
            }
        });
        try {
            return result.get(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException failure) {
            // Once claimed, release the database fence only after the save finishes.
            Result completion = stopOrWait(claimed, result);
            Thread.currentThread()
                .interrupt();
            return completion;
        } catch (TimeoutException failure) {
            return stopOrWait(claimed, result);
        } catch (ExecutionException failure) {
            CointCore.LOG.warn("Offline spawn request failed on the server thread", failure);
            return Result.of("unknown");
        }
    }

    private static Result stopOrWait(AtomicBoolean claimed, CompletableFuture<Result> result) {
        if (claimed.compareAndSet(false, true)) return Result.of("busy");
        return result.exceptionally(failure -> Result.of("unknown"))
            .join();
    }

    private static Result apply(UUID player, UUID request, long expires, boolean move) {
        MinecraftServer server = MinecraftServer.getServer();
        WorldServer overworld = DimensionManager.getWorld(0);
        if (server == null || !server.isServerRunning() || overworld == null) return Result.of("busy");

        for (Object entry : server.getConfigurationManager().playerEntityList) {
            if (entry instanceof EntityPlayerMP online && player.equals(online.getUniqueID())) {
                Result confirmed = receipt(online.getEntityData(), request);
                return confirmed != null ? confirmed : Result.of(move ? "online" : "absent");
            }
        }
        if (move && PlayerInventoryAccess.writeBlock(player) != null) return Result.of("busy");

        Path file = overworld.getSaveHandler()
            .getWorldDirectory()
            .toPath()
            .resolve("playerdata")
            .resolve(player + ".dat");
        try {
            if (Files.notExists(file)) {
                return Files.exists(file.resolveSibling(file.getFileName() + "_old")) ? Result.of("unknown")
                    : Result.of(move ? "no_data" : "absent");
            }
            NBTTagCompound data = read(file);
            NBTTagCompound forgeData = data.getCompoundTag("ForgeData");
            Result confirmed = receipt(forgeData, request);
            if (confirmed != null || !move) return confirmed != null ? confirmed : Result.of("absent");
            if (expired(expires)) return Result.of("expired");
            if (data.hasKey("Riding") || data.hasKey("RootVehicle")) return Result.of("mounted");
            if (data.hasKey("Health", 99) && data.getFloat("Health") <= 0.0F) return Result.of("dead");

            long now = Instant.now()
                .getEpochSecond();
            NBTTagCompound persisted = forgeData.getCompoundTag(EntityPlayer.PERSISTED_NBT_TAG);
            if (persisted.getCompoundTag(RECEIPT)
                .getLong("at") + 3600 > now) return Result.of("cooldown");

            ChunkCoordinates spawn = overworld.getSpawnPoint();
            NBTTagList position = vector(spawn.posX + 0.5D, spawn.posY, spawn.posZ + 0.5D);
            data.setTag("Pos", position);
            data.setTag("Motion", vector(0, 0, 0));
            data.setInteger("Dimension", 0);
            data.setFloat("FallDistance", 0.0F);
            data.setBoolean("Sleeping", false);
            data.setShort("SleepTimer", (short) 0);
            data.setBoolean("OnGround", false);

            NBTTagCompound marker = new NBTTagCompound();
            marker.setString("id", request.toString());
            marker.setLong("at", now);
            persisted.setTag(RECEIPT, marker);
            forgeData.setTag(EntityPlayer.PERSISTED_NBT_TAG, persisted);
            data.setTag("ForgeData", forgeData);
            if (!save(file, data, expires)) return Result.of("expired");

            NBTTagCompound saved = read(file);
            Result verified = receipt(saved.getCompoundTag("ForgeData"), request);
            return verified != null && saved.getInteger("Dimension") == 0 && position.equals(saved.getTag("Pos"))
                ? verified
                : Result.of("unknown");
        } catch (IOException | RuntimeException error) {
            CointCore.LOG.warn("Offline spawn could not confirm request {}", request, error);
            return Result.of("unknown");
        }
    }

    private static Result receipt(NBTTagCompound forgeData, UUID request) {
        NBTTagCompound marker = forgeData.getCompoundTag(EntityPlayer.PERSISTED_NBT_TAG)
            .getCompoundTag(RECEIPT);
        long at = marker.getLong("at");
        return at > 0 && request.toString()
            .equals(marker.getString("id")) ? new Result("moved", at) : null;
    }

    private static NBTTagList vector(double x, double y, double z) {
        NBTTagList list = new NBTTagList();
        list.appendTag(new NBTTagDouble(x));
        list.appendTag(new NBTTagDouble(y));
        list.appendTag(new NBTTagDouble(z));
        return list;
    }

    private static NBTTagCompound read(Path file) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) > 16L * 1024L * 1024L) {
            throw new IOException("Player data is not a regular save of supported size");
        }
        try (InputStream input = Files.newInputStream(file)) {
            return CompressedStreamTools.readCompressed(input);
        }
    }

    private static boolean save(Path file, NBTTagCompound data, long expires) throws IOException {
        Path directory = file.getParent();
        Path staged = Files.createTempFile(directory, ".spawn-", ".tmp");
        Path backup = null;
        try {
            try (OutputStream output = Files.newOutputStream(staged)) {
                CompressedStreamTools.writeCompressed(data, output);
            }
            force(staged);
            backup = Files.createTempFile(directory, ".spawn-backup-", ".tmp");
            Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
            force(backup);
            if (expired(expires)) return false;

            Files.move(
                backup,
                file.resolveSibling(file.getFileName() + "_old"),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } finally {
            Files.deleteIfExists(staged);
            if (backup != null) Files.deleteIfExists(backup);
        }
    }

    private static void force(Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    private static boolean expired(long expires) {
        long now = Instant.now()
            .getEpochSecond();
        return now >= expires || expires > now + 30;
    }

    private static UUID parseUuid(String raw) {
        UUID parsed = UUID.fromString(raw);
        if (!parsed.toString()
            .equals(raw)) throw new IllegalArgumentException("Invalid UUID");
        return parsed;
    }

    @Desugar
    private record Result(String state, long savedAt) {

        private static Result of(String state) {
            return new Result(state, 0);
        }
    }
}
