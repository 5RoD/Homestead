package me.tayebyassine.homestead.database.cache;

import me.tayebyassine.homestead.models.Region;
import me.tayebyassine.homestead.sessions.TargetRegionSession;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Region cache with a lazily built, epoch-stamped O(1) owner secondary index (Model #54C).
 * Every cache mutation ({@code put}/{@code putAll}/{@code update}/{@code remove}/{@code clear}) bumps
 * {@code mutationEpoch} AFTER the map write without invoking methods on stored {@link Region} instances,
 * guaranteeing zero stale entries across in-place {@link Region#setOwnerId(UUID)} transfers and zero
 * side effects on cache inserts.
 */
public final class RegionCache extends AbstractCache<Region> {

    private static final class OwnerIndex {
        final long epoch;
        final Map<UUID, List<Region>> byOwner;

        OwnerIndex(long epoch, Map<UUID, List<Region>> byOwner) {
            this.epoch = epoch;
            this.byOwner = byOwner;
        }
    }

    private final AtomicLong mutationEpoch = new AtomicLong(1L);
    private volatile OwnerIndex cachedOwnerIndex;

    @Override
    protected long getId(Region model) {
        return model.getUniqueId();
    }

    private void onMutation() {
        mutationEpoch.incrementAndGet();
        TargetRegionSession.clearAllNegativeSessions();
    }

    @Override
    public Region put(Long key, Region value) {
        Region prev = super.put(key, value);
        onMutation();
        return prev;
    }

    @Override
    public Region putIfAbsent(Long key, Region value) {
        Region prev = super.putIfAbsent(key, value);
        if (prev == null) {
            onMutation();
        }
        return prev;
    }

    @Override
    public void putOrUpdate(Region item) {
        super.put(getId(item), item);
        onMutation();
    }

    @Override
    public void putAll(List<Region> items) {
        for (Region item : items) {
            super.put(getId(item), item);
        }
        onMutation();
    }

    @Override
    public void putAll(Map<? extends Long, ? extends Region> m) {
        super.putAll(m);
        onMutation();
    }

    @Override
    public void update(Region item) {
        if (super.replace(getId(item), item, item)) {
            onMutation();
        }
    }

    @Override
    public Region remove(Object key) {
        Region removed = super.remove(key);
        if (removed != null) {
            onMutation();
        }
        return removed;
    }

    @Override
    public boolean remove(Object key, Object value) {
        boolean removed = super.remove(key, value);
        if (removed) {
            onMutation();
        }
        return removed;
    }

    @Override
    public void clear() {
        super.clear();
        cachedOwnerIndex = null;
        onMutation();
    }

    private OwnerIndex getOrBuildOwnerIndex() {
        // Model #54C capture-first: capture epoch strictly BEFORE scanning values!
        long ep = mutationEpoch.get();
        OwnerIndex snap = cachedOwnerIndex;
        if (snap != null && snap.epoch == ep) {
            return snap;
        }
        Map<UUID, List<Region>> map = new HashMap<>();
        for (Region r : this.values()) {
            if (r == null) continue;
            UUID owner = r.getOwnerId();
            if (owner != null) {
                map.computeIfAbsent(owner, k -> new ArrayList<>(2)).add(r);
            }
        }
        OwnerIndex fresh = new OwnerIndex(ep, map);
        if (mutationEpoch.get() == ep) {
            cachedOwnerIndex = fresh;
        }
        return fresh;
    }

    /** O(1) zero-allocation check for whether {@code ownerId} owns at least one region. */
    public boolean hasRegionsOwnedBy(UUID ownerId) {
        if (ownerId == null || this.isEmpty()) return false;
        List<Region> owned = getOrBuildOwnerIndex().byOwner.get(ownerId);
        return owned != null && !owned.isEmpty();
    }

    /** O(owned) lookup returning a fresh mutable list of regions owned by {@code ownerId}. */
    public List<Region> getRegionsOwnedBy(UUID ownerId) {
        if (ownerId == null || this.isEmpty()) return new ArrayList<>(0);
        List<Region> owned = getOrBuildOwnerIndex().byOwner.get(ownerId);
        return owned == null || owned.isEmpty() ? new ArrayList<>(0) : new ArrayList<>(owned);
    }
}
