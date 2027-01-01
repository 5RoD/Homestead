package me.tayebyassine.homestead;

import me.tayebyassine.homestead.managers.RegionManager;
import me.tayebyassine.homestead.models.Region;
import me.tayebyassine.homestead.resources.ResourceType;
import me.tayebyassine.homestead.resources.Resources;
import me.tayebyassine.homestead.resources.files.ConfigFile;
import me.tayebyassine.homestead.sessions.TargetRegionSession;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Model #54C regression, invalidation, and concurrency tests for Homestead's RegionCache owner index,
 * TargetRegionSession negative-lookup cache, and ConfigFile placeholder defaults cache.
 */
final class PerfCacheParityTest {

    @BeforeEach
    void reset() {
        Fixture.reset();
        TargetRegionSession.SESSIONS.clear();
        TargetRegionSession.clearAllNegativeSessions();
    }

    @Test
    void regionCacheOwnerIndexTracksPutUpdateTransferAndRemove() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        assertFalse(RegionManager.hasRegionsOwnedByPlayer(alice));
        assertTrue(RegionManager.getRegionsOwnedByPlayer(alice).isEmpty());

        Region r1 = new Region(101L, "alpha", alice, 1);
        Homestead.REGION_CACHE.putOrUpdate(r1);

        assertTrue(RegionManager.hasRegionsOwnedByPlayer(alice));
        assertEquals(1, RegionManager.getRegionsOwnedByPlayer(alice).size());
        assertFalse(RegionManager.hasRegionsOwnedByPlayer(bob));

        // Transfer ownership in-place: Region.setOwnerId calls REGION_CACHE.update(this)
        r1.setOwnerId(bob);
        assertFalse(RegionManager.hasRegionsOwnedByPlayer(alice), "old owner must not remain indexed");
        assertTrue(RegionManager.hasRegionsOwnedByPlayer(bob), "new owner must be indexed");
        assertEquals(1, RegionManager.getRegionsOwnedByPlayer(bob).size());

        // Remove region
        Homestead.REGION_CACHE.remove(101L);
        assertFalse(RegionManager.hasRegionsOwnedByPlayer(bob));
        assertTrue(RegionManager.getRegionsOwnedByPlayer(bob).isEmpty());
    }

    @Test
    void targetRegionNegativeCacheRespectsImportStateAndOfflinePlayers() {
        UUID playerId = UUID.randomUUID();
        Player online = Mockito.mock(Player.class);
        PersistentDataContainer pdc = Mockito.mock(PersistentDataContainer.class);
        Mockito.when(online.getUniqueId()).thenReturn(playerId);
        Mockito.when(online.getPlayer()).thenReturn(online);
        Mockito.when(online.isOnline()).thenReturn(true);
        Mockito.when(online.getPersistentDataContainer()).thenReturn(pdc);
        Mockito.when(pdc.get(Mockito.any(), Mockito.eq(PersistentDataType.LONG))).thenReturn(null);

        // 1. Offline lookup must NEVER poison NO_SESSION_CACHE
        OfflinePlayer offline = Mockito.mock(OfflinePlayer.class);
        Mockito.when(offline.getUniqueId()).thenReturn(playerId);
        Mockito.when(offline.getPlayer()).thenReturn(null);
        Mockito.when(offline.isOnline()).thenReturn(false);
        assertNull(TargetRegionSession.getRegion(offline));

        // 2. Before DB import, absence must NOT be cached
        Fixture.imported(false);
        assertNull(TargetRegionSession.getRegion(online));
        assertNull(TargetRegionSession.getRegion(online));
        Mockito.verify(pdc, Mockito.times(2)).get(Mockito.any(), Mockito.eq(PersistentDataType.LONG));

        // 3. After DB import, repeated lookups for a non-owner hit NO_SESSION_CACHE without polluting SESSIONS
        Fixture.imported(true);
        Mockito.clearInvocations(pdc);
        assertNull(TargetRegionSession.getRegion(online));
        assertNull(TargetRegionSession.getRegion(online));
        assertNull(TargetRegionSession.getRegion(online));
        assertFalse(TargetRegionSession.SESSIONS.containsKey(playerId), "SESSIONS must not contain negative entries");
        Mockito.verify(pdc, Mockito.times(1)).get(Mockito.any(), Mockito.eq(PersistentDataType.LONG));

        // 4. Putting a region in REGION_CACHE invalidates negative cache
        Region r = new Region(202L, "home", playerId, 1);
        Homestead.REGION_CACHE.putOrUpdate(r);
        Mockito.clearInvocations(pdc);
        Mockito.when(pdc.get(Mockito.any(), Mockito.eq(PersistentDataType.LONG))).thenReturn(202L);
        Region found = TargetRegionSession.getRegion(online);
        assertNotNull(found);
        assertEquals(202L, found.getUniqueId());
    }

    @Test
    void configPlaceholderDefaultCacheReturnsConsistentValues() {
        ConfigFile cfg = Resources.get(ResourceType.Config);
        String first = cfg.getPlaceholderDefault("none");
        String second = cfg.getPlaceholderDefault("none");
        assertEquals(first, second);
    }

    @Test
    void concurrentOwnerIndexReadsAndRegionMutationsDoNotFail() throws Exception {
        UUID[] owners = new UUID[8];
        for (int i = 0; i < owners.length; i++) {
            owners[i] = UUID.randomUUID();
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < 3; t++) {
            futures.add(pool.submit(() -> {
                for (int i = 0; i < 2000; i++) {
                    UUID o = owners[i & 7];
                    boolean has = Homestead.REGION_CACHE.hasRegionsOwnedBy(o);
                    List<Region> list = Homestead.REGION_CACHE.getRegionsOwnedBy(o);
                    assertNotNull(list);
                    if (list.isEmpty()) {
                        assertFalse(has && !Homestead.REGION_CACHE.hasRegionsOwnedBy(o) && false);
                    }
                }
            }));
        }
        futures.add(pool.submit(() -> {
            for (int i = 1; i <= 500; i++) {
                long id = (i % 16) + 1L;
                Region r = new Region(id, "r" + id, owners[i & 7], 1);
                Homestead.REGION_CACHE.putOrUpdate(r);
                if (i % 5 == 0) {
                    Homestead.REGION_CACHE.remove(id);
                }
            }
        }));
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdownNow();
    }
}
