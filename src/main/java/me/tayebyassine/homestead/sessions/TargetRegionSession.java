package me.tayebyassine.homestead.sessions;

import me.tayebyassine.homestead.Homestead;
import me.tayebyassine.homestead.database.Database;
import me.tayebyassine.homestead.managers.RegionManager;
import me.tayebyassine.homestead.models.Region;
import me.tayebyassine.homestead.resources.ResourceType;
import me.tayebyassine.homestead.resources.Resources;
import me.tayebyassine.homestead.resources.files.RegionsFile;
import me.tayebyassine.homestead.util.minecraft.players.PlayerUtility;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/**
 * Manages the "target region" session for each player. The target region is the region that subsequent
 * actions (claim, unclaim, set spawn, etc.) will operate on.
 */
public final class TargetRegionSession {

    public static final HashMap<UUID, Long> SESSIONS = new SessionMap<>();
    /**
     * Model #54C: separate negative-lookup cache for players with no PDC target session after DB import.
     * Kept outside {@link #SESSIONS} so {@code SESSIONS.containsKey(uuid)} semantics stay 100% unchanged.
     */
    private static final java.util.Set<UUID> NO_SESSION_CACHE = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Random random = new Random();
    private static volatile NamespacedKey pdcKey;

    private static NamespacedKey getPdcKey() {
        NamespacedKey k = pdcKey;
        if (k == null) {
            k = new NamespacedKey(Homestead.getInstance(), "target-region");
            pdcKey = k;
        }
        return k;
    }

    private TargetRegionSession() {
        throw new AssertionError("Uninstantiable class");
    }


    /**
     * Creates a new session for the given player targeting a specific region.
     */
    public static void newSession(Player player, Region region) {
        putSession(player, region.getUniqueId());
    }

    /**
     * Creates a new session for the given player, automatically selecting the first region they own.
     */
    public static void newSession(Player player) {
        List<Region> regions = RegionManager.getRegionsOwnedByPlayer(player);

        if (!regions.isEmpty()) {
            putSessionIfAbsent(player, regions.getFirst().getUniqueId());
        } else {
            putSessionIfAbsent(player, -1L);
        }
    }

    /** Package-private helper for {@link SessionMap} direct mutations. */
    static void clearNegativeSessionObj(Object key) {
        if (key instanceof UUID u && !NO_SESSION_CACHE.isEmpty()) {
            NO_SESSION_CACHE.remove(u);
        }
    }

    /** Clears a cached negative-session entry for {@code playerId}. */
    public static void clearNegativeSession(UUID playerId) {
        if (playerId != null && !NO_SESSION_CACHE.isEmpty()) {
            NO_SESSION_CACHE.remove(playerId);
        }
    }

    /** Clears all cached negative-session entries (e.g., on region cache mutation or bulk import). */
    public static void clearAllNegativeSessions() {
        if (!NO_SESSION_CACHE.isEmpty()) {
            NO_SESSION_CACHE.clear();
        }
    }

    /**
     * Returns the target region for the given player.
     */
    public static Region getRegion(OfflinePlayer player) {
        UUID uuid = player.getUniqueId();
        Long session = SESSIONS.get(uuid);

        if (session == null && !NO_SESSION_CACHE.contains(uuid)) {
            Player online = player.getPlayer();

            if (online != null) {
                Long persisted = online.getPersistentDataContainer().get(getPdcKey(), PersistentDataType.LONG);

                if (persisted != null) {
                    session = persisted;
                    SESSIONS.put(uuid, persisted);
                } else if (Database.isImported() && NO_SESSION_CACHE.size() < 8192) {
                    // Model #54C: cache PDC absence ONLY when the online player's PDC was actually inspected
                    // AND Database.isImported() == true; bounded to 8192 entries and cleared on mutations.
                    NO_SESSION_CACHE.add(uuid);
                }
            }
        }

        long regionId = session == null ? -1L : session;

        Region region = regionId > 0L ? RegionManager.findRegion(regionId) : null;

        // Access may have ended since the target was set.
        if (region != null && !PlayerUtility.belongsToRegion(region, player)) {
            region = null;
        }

        // Never choose another one while the regions are still being loaded.
        if (region == null && Database.isImported() && Resources.<RegionsFile>get(ResourceType.Regions).isAutoSetTargetRegion() && player.isOnline() && RegionManager.hasRegionsOwnedByPlayer(uuid)) {
            randomizeRegion((Player) player);

            return getRegion(player);
        }

        return region;
    }

    /**
     * Checks whether the given player has an active target-region session that resolves to a valid region.
     */
    public static boolean hasSession(Player player) {
        return SESSIONS.containsKey(player.getUniqueId()) && getRegion(player) != null;
    }

    /**
     * Sets the target region for the given player.
     */
    public static void setRegion(OfflinePlayer player, Region region) {
        putSession(player, region.getUniqueId());
    }

    /**
     * Sets the target region for the given player by region name.
     */
    public static void setRegion(OfflinePlayer player, String regionName) {
        Region region = RegionManager.findRegion(regionName);

        if (region == null) return;

        putSession(player, region.getUniqueId());
    }

    /**
     * Randomly select one of the regions owned by the given player and set it as the target.
     */
    public static void randomizeRegion(Player player) {
        List<Region> regions = RegionManager.getRegionsOwnedByPlayer(player);

        if (regions.isEmpty()) {
            putSession(player, null);
        } else {
            int randomIndex = random.nextInt(regions.size());

            setRegion(player, regions.get(randomIndex));
        }
    }

    /**
     * Removes the target-region session for the given player.
     */
    public static void removeSession(Player player) {
        SESSIONS.remove(player.getUniqueId());
        NO_SESSION_CACHE.remove(player.getUniqueId());
        saveToPersistentData(player, null);
    }

    private static void putSession(OfflinePlayer player, Long regionId) {
        NO_SESSION_CACHE.remove(player.getUniqueId());
        if (regionId == null) {
            SESSIONS.remove(player.getUniqueId());
        } else {
            SESSIONS.put(player.getUniqueId(), regionId);
        }
        saveToPersistentData(player, regionId);
    }

    private static void putSessionIfAbsent(OfflinePlayer player, long regionId) {
        NO_SESSION_CACHE.remove(player.getUniqueId());
        if (SESSIONS.putIfAbsent(player.getUniqueId(), regionId) == null) {
            saveToPersistentData(player, regionId);
        }
    }

    private static void saveToPersistentData(OfflinePlayer player, Long regionId) {
        Player online = player.getPlayer();
        if (online == null) return;

        PersistentDataContainer pdc = online.getPersistentDataContainer();

        if (regionId == null || regionId <= 0) {
            pdc.remove(getPdcKey());
        } else {
            pdc.set(getPdcKey(), PersistentDataType.LONG, regionId);
        }
    }

    private static Long loadFromPersistentData(OfflinePlayer player) {
        Player online = player.getPlayer();
        if (online == null) return null;

        return online.getPersistentDataContainer().get(getPdcKey(), PersistentDataType.LONG);
    }
}
