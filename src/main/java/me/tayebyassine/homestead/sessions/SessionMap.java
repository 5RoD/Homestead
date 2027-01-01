package me.tayebyassine.homestead.sessions;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Preserve the HashMap field descriptor used by existing plugins. All operations,
 * including putIfAbsent and collection views, must use the same concurrent map.
 */
final class SessionMap<K, V> extends HashMap<K, V> {
    private final ConcurrentHashMap<K, V> sessions = new ConcurrentHashMap<>();

    @Override public int size() { return sessions.size(); }
    @Override public boolean isEmpty() { return sessions.isEmpty(); }
    @Override public boolean containsKey(Object key) { return sessions.containsKey(key); }
    @Override public boolean containsValue(Object value) { return sessions.containsValue(value); }
    @Override public V get(Object key) { return sessions.get(key); }
    @Override public V getOrDefault(Object key, V value) { return sessions.getOrDefault(key, value); }
    @Override public V put(K key, V value) { TargetRegionSession.clearNegativeSessionObj(key); return sessions.put(key, value); }
    @Override public V putIfAbsent(K key, V value) { TargetRegionSession.clearNegativeSessionObj(key); return sessions.putIfAbsent(key, value); }
    @Override public void putAll(Map<? extends K, ? extends V> map) { TargetRegionSession.clearAllNegativeSessions(); sessions.putAll(map); }
    @Override public V remove(Object key) { TargetRegionSession.clearNegativeSessionObj(key); return sessions.remove(key); }
    @Override public boolean remove(Object key, Object value) { TargetRegionSession.clearNegativeSessionObj(key); return sessions.remove(key, value); }
    @Override public void clear() { TargetRegionSession.clearAllNegativeSessions(); sessions.clear(); }
    @Override public Set<K> keySet() { return sessions.keySet(); }
    @Override public Collection<V> values() { return sessions.values(); }
    @Override public Set<Map.Entry<K, V>> entrySet() { return sessions.entrySet(); }
    @Override public V replace(K key, V value) { return sessions.replace(key, value); }
    @Override public boolean replace(K key, V old, V value) { return sessions.replace(key, old, value); }
    @Override public void forEach(BiConsumer<? super K, ? super V> action) { sessions.forEach(action); }
    @Override public void replaceAll(BiFunction<? super K, ? super V, ? extends V> f) { sessions.replaceAll(f); }
    @Override public Object clone() { return new HashMap<>(sessions); }

    @Override
    public V computeIfAbsent(K key, Function<? super K, ? extends V> f) {
        return sessions.computeIfAbsent(key, f);
    }

    @Override
    public V computeIfPresent(K key, BiFunction<? super K, ? super V, ? extends V> f) {
        return sessions.computeIfPresent(key, f);
    }

    @Override
    public V compute(K key, BiFunction<? super K, ? super V, ? extends V> f) {
        return sessions.compute(key, f);
    }

    @Override
    public V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> f) {
        return sessions.merge(key, value, f);
    }
}
