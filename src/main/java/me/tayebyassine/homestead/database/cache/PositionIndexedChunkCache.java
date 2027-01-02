package me.tayebyassine.homestead.database.cache;

import me.tayebyassine.homestead.models.RegionChunk;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class PositionIndexedChunkCache {

    private final ConcurrentHashMap<UUID, ConcurrentHashMap<Long, RegionChunk>> byWorld = new ConcurrentHashMap<>();

    private static long pack(int x, int z) {
        return (((long) x) << 32) | (z & 0xFFFFFFFFL);
    }

    public void add(RegionChunk chunk) {
        byWorld.computeIfAbsent(chunk.getWorldId(), ignored -> new ConcurrentHashMap<>())
                .put(pack(chunk.getX(), chunk.getZ()), chunk);
    }

    public void remove(RegionChunk chunk) {
        ConcurrentHashMap<Long, RegionChunk> worldMap = byWorld.get(chunk.getWorldId());
        if (worldMap != null) {
            worldMap.computeIfPresent(pack(chunk.getX(), chunk.getZ()),
                    (key, current) -> current == chunk ? null : current);
        }
    }

    public RegionChunk get(UUID worldId, int x, int z) {
        if (byWorld.isEmpty()) {
            return null;
        }
        ConcurrentHashMap<Long, RegionChunk> worldMap = byWorld.get(worldId);
        return worldMap == null ? null : worldMap.get(pack(x, z));
    }

    public RegionChunk get(ChunkPositionKey key) {
        return get(key.worldId(), key.x(), key.z());
    }

    public void clear() {
        byWorld.clear();
    }

    public void putAll(List<RegionChunk> items) {
        for (RegionChunk item : items) {
            add(item);
        }
    }
}