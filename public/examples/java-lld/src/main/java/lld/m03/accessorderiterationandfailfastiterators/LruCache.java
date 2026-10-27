package lld.m03.accessorderiterationandfailfastiterators;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A least-recently-used cache built on {@code LinkedHashMap} in access order. {@code get} and
 * {@code put} both count as a use. Not thread-safe: even {@code get} mutates the structure.
 */
public final class LruCache<K, V> extends LinkedHashMap<K, V> {

    private final int capacity;

    public LruCache(int capacity) {
        super(16, 0.75f, true); // true = access order
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be positive: " + capacity);
        }
        this.capacity = capacity;
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
        return size() > capacity; // called after each insertion
    }
}
