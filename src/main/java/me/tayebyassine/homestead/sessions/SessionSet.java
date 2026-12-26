package me.tayebyassine.homestead.sessions;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.Spliterator;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Existing plugins link to SESSIONS as a HashSet. Keep that field type while
 * allowing a player to leave during iteration on another region thread.
 */
final class SessionSet<E> extends HashSet<E> {
    private final Set<E> sessions = ConcurrentHashMap.newKeySet();

    @Override public int size() { return sessions.size(); }
    @Override public boolean isEmpty() { return sessions.isEmpty(); }
    @Override public boolean contains(Object value) { return sessions.contains(value); }
    @Override public boolean add(E value) { return sessions.add(value); }
    @Override public boolean remove(Object value) { return sessions.remove(value); }
    @Override public void clear() { sessions.clear(); }
    @Override public Iterator<E> iterator() { return sessions.iterator(); }
    @Override public Spliterator<E> spliterator() { return sessions.spliterator(); }
    @Override public Object[] toArray() { return sessions.toArray(); }
    @Override public <T> T[] toArray(T[] array) { return sessions.toArray(array); }
    @Override public Object clone() { return new HashSet<>(sessions); }
}
