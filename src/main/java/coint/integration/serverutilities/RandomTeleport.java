package coint.integration.serverutilities;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.block.Block;
import net.minecraft.command.CommandException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.MathHelper;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.util.ForgeDirection;

import com.gtnewhorizon.gtnhlib.eventbus.EventBusSubscriber;

import coint.CointConfig;
import coint.CointCore;
import coint.cluster.ClusterHub;
import coint.cluster.GuestGuard;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import serverutils.ServerUtilities;
import serverutils.ServerUtilitiesConfig;
import serverutils.data.ClaimedChunks;
import serverutils.data.ServerUtilitiesPlayerData;
import serverutils.data.TeleportType;
import serverutils.lib.command.CommandUtils;
import serverutils.lib.math.ChunkDimPos;
import serverutils.lib.math.TeleporterDimPos;

@EventBusSubscriber
public final class RandomTeleport {

    private static final int WORLD_LIMIT = 30_000_000;
    private static final Map<UUID, Search> pending = new LinkedHashMap<>();

    private RandomTeleport() {}

    private static boolean onHub() {
        return CointConfig.cluster.enabled && ClusterHub.isHub();
    }

    public static void request(EntityPlayerMP player) {
        if (onHub()) throw new CommandException("Команда /rtp недоступна на Hub.");
        if (pending.containsKey(player.getUniqueID())) throw new CommandException("Поиск места уже идёт.");
        ServerUtilitiesPlayerData data = ServerUtilitiesPlayerData.get(CommandUtils.getForgePlayer(player));
        data.checkTeleportCooldown(player, TeleportType.RTP);

        double min = ServerUtilitiesConfig.world.rtp_min_distance;
        double max = ServerUtilitiesConfig.world.rtp_max_distance;
        int tries = ServerUtilitiesConfig.world.rtp_max_tries;
        if (!Double.isFinite(min) || !Double.isFinite(max) || min < 0 || max < min || tries < 1) {
            throw new CommandException("Проверьте параметры rtp_min_distance, rtp_max_distance и rtp_max_tries в SU.");
        }
        pending.put(player.getUniqueID(), new Search(player, data, min, max, tries));
        player.addChatMessage(new ChatComponentText("Ищу безопасное место в текущем измерении…"));
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        pending.remove(event.player.getUniqueID());
    }

    @SubscribeEvent
    public static void onTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || pending.isEmpty()) return;
        // A bad column in a void or cave world must not cause a burst of chunk generation in one tick.
        Iterator<Search> searches = pending.values()
            .iterator();
        Search search = searches.next();
        searches.remove();
        EntityPlayerMP player = search.player;
        if (!player.isEntityAlive() || !player.mcServer.getConfigurationManager().playerEntityList.contains(player))
            return;
        if (player.worldObj != search.world || onHub() || !GuestGuard.canUseCommand(player, "rtp")) {
            player.addChatMessage(new ChatComponentText("Поиск места для /rtp отменён."));
            return;
        }

        try {
            ChunkCoordinates column = search.nextColumn();
            TeleporterDimPos destination = column == null ? null : find(search.world, column.posX, column.posZ);
            if (destination != null) {
                search.data.checkTeleportCooldown(player, TeleportType.RTP);
                search.data.teleport(destination, TeleportType.RTP, null);
            } else if (search.remaining > 0) {
                pending.put(player.getUniqueID(), search);
            } else {
                failed(player);
            }
        } catch (CommandException e) {
            ChatComponentTranslation message = new ChatComponentTranslation(e.getMessage(), e.getErrorOjbects());
            message.getChatStyle()
                .setColor(EnumChatFormatting.RED);
            player.addChatMessage(message);
        } catch (RuntimeException e) {
            CointCore.LOG.warn("[RTP] Search failed in dimension {}", search.world.provider.dimensionId, e);
            failed(player);
        }
    }

    public static void failed(EntityPlayerMP player) {
        player.addChatMessage(ServerUtilities.lang(player, "serverutilities.lang.rtp.fail"));
    }

    private static boolean allowedColumn(WorldServer world, int x, int z) {
        if (x <= -WORLD_LIMIT || x >= WORLD_LIMIT || z <= -WORLD_LIMIT || z >= WORLD_LIMIT) return false;
        return ClaimedChunks.instance == null
            || ClaimedChunks.instance.getChunk(new ChunkDimPos(x >> 4, z >> 4, world.provider.dimensionId)) == null;
    }

    private static TeleporterDimPos find(WorldServer world, int x, int z) {
        if (!allowedColumn(world, x, z)) return null;
        ChunkProviderServer provider = world.theChunkProviderServer;
        boolean alreadyLoaded = provider.chunkExists(x >> 4, z >> 4);
        try {
            if (!loadColumn(world, x, z)) return null;
            if (world.provider.dimensionId == ServerUtilitiesConfig.world.spawn_dimension
                && world.getBiomeGenForCoords(x, z).biomeName.contains("Ocean")) return null;
            int height = world.getActualHeight();
            for (int feet = height - 2; feet > 0; feet--) {
                if (safeLanding(world, x, feet, z)) {
                    return TeleporterDimPos.of(x + 0.5D, feet, z + 0.5D, world.provider.dimensionId);
                }
            }
            return null;
        } finally {
            if (!alreadyLoaded) provider.unloadChunksIfNotNearSpawn(x >> 4, z >> 4);
        }
    }

    /** Recheck a chosen spot immediately before ServerUtilities completes its warmup. */
    public static boolean validateDestination(EntityPlayerMP player, TeleporterDimPos destination) {
        if (onHub() || !GuestGuard.canUseCommand(player, "rtp")) return false;
        WorldServer world = player.getServerForPlayer();
        if (world.provider.dimensionId != destination.dim) return false;
        int x = MathHelper.floor_double(destination.posX);
        int y = MathHelper.floor_double(destination.posY);
        int z = MathHelper.floor_double(destination.posZ);
        if (!allowedColumn(world, x, z) || y < 1 || y + 1 >= world.getActualHeight()) return false;
        ChunkProviderServer provider = world.theChunkProviderServer;
        boolean alreadyLoaded = provider.chunkExists(x >> 4, z >> 4);
        boolean safe = false;
        try {
            safe = loadColumn(world, x, z) && safeLanding(world, x, y, z);
            return safe;
        } catch (RuntimeException e) {
            CointCore.LOG.warn("[RTP] Could not verify landing in dimension {}", destination.dim, e);
            return false;
        } finally {
            if (!alreadyLoaded && !safe) provider.unloadChunksIfNotNearSpawn(x >> 4, z >> 4);
        }
    }

    private static boolean loadColumn(WorldServer world, int x, int z) {
        boolean findingSpawn = world.findingSpawnPoint;
        world.findingSpawnPoint = true;
        try {
            Chunk chunk = world.theChunkProviderServer.loadChunk(x >> 4, z >> 4);
            return chunk != null && !chunk.isEmpty();
        } finally {
            world.findingSpawnPoint = findingSpawn;
        }
    }

    private static boolean safeLanding(WorldServer world, int x, int y, int z) {
        if (!world.isAirBlock(x, y, z) || !world.isAirBlock(x, y + 1, z)) return false;
        Block ground = world.getBlock(x, y - 1, z);
        return ground != Blocks.cactus && !(world.provider.isHellWorld && ground == Blocks.bedrock)
            && !ground.getMaterial()
                .isLiquid()
            && ground.isSideSolid(world, x, y - 1, z, ForgeDirection.UP);
    }

    private static final class Search {

        final EntityPlayerMP player;
        final ServerUtilitiesPlayerData data;
        final WorldServer world;
        final double min, max;
        final int centerX, centerZ;
        final int nearbyTries;
        int remaining;

        Search(EntityPlayerMP player, ServerUtilitiesPlayerData data, double min, double max, int tries) {
            this.player = player;
            this.data = data;
            this.world = player.getServerForPlayer();
            this.min = min;
            this.max = max;
            this.remaining = tries;
            boolean spawnDimension = world.provider.dimensionId == ServerUtilitiesConfig.world.spawn_dimension;
            ChunkCoordinates spawn = spawnDimension ? null : world.getSpawnPoint();
            centerX = spawn == null ? 0 : spawn.posX;
            centerZ = spawn == null ? 0 : spawn.posZ;
            // Small islands and stations may have no terrain at the normal distance.
            nearbyTries = spawnDimension ? 0 : Math.min(16, tries / 4);
        }

        ChunkCoordinates nextColumn() {
            if (remaining-- <= nearbyTries) return loadedColumn();
            double distance = min + world.rand.nextDouble() * (max - min);
            double angle = world.rand.nextDouble() * Math.PI * 2;
            double x = centerX + Math.cos(angle) * distance;
            double z = centerZ + Math.sin(angle) * distance;
            if (!(Math.abs(x) < WORLD_LIMIT && Math.abs(z) < WORLD_LIMIT)) return null;
            return new ChunkCoordinates(MathHelper.floor_double(x), 0, MathHelper.floor_double(z));
        }

        private ChunkCoordinates loadedColumn() {
            List<Chunk> chunks = world.theChunkProviderServer.loadedChunks;
            if (chunks.isEmpty()) return null;
            Chunk chunk = chunks.get(world.rand.nextInt(chunks.size()));
            int x = chunk.xPosition * 16 + world.rand.nextInt(16);
            int z = chunk.zPosition * 16 + world.rand.nextInt(16);
            double distance = Math.hypot(x + 0.5D - player.posX, z + 0.5D - player.posZ);
            return distance >= 2 && distance <= max ? new ChunkCoordinates(x, 0, z) : null;
        }
    }
}
