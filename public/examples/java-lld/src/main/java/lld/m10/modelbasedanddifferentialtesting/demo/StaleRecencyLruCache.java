package lld.m10.modelbasedanddifferentialtesting.demo;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Mutant for the differential test: eviction order follows insertion order, not recency, because
 * {@code get} never refreshes the entry. Looks like an LRU on short, write-only scripts.
 */
public final class StaleRecencyLruCache {
    private final int capacity;
    private final Map<Integer, Integer> values = new HashMap<>();
    private final java.util.ArrayDeque<Integer> order = new java.util.ArrayDeque<>(); // oldest insertion first

    public StaleRecencyLruCache(int capacity) {
        this.capacity = capacity;
    }

    public Optional<Integer> get(int key) {
        return Optional.ofNullable(values.get(key));
    }

    public Optional<Integer> put(int key, int value) {
        if (values.containsKey(key)) {
            values.put(key, value);
            order.remove(key);
            order.addLast(key);
            return Optional.empty();
        }
        Optional<Integer> evicted = Optional.empty();
        if (values.size() == capacity) {
            int eldest = order.removeFirst();
            values.remove(eldest);
            evicted = Optional.of(eldest);
        }
        values.put(key, value);
        order.addLast(key);
        return evicted;
    }

    public boolean remove(int key) {
        if (values.remove(key) == null) {
            return false;
        }
        order.remove((Integer) key);
        return true;
    }

    public int size() {
        return values.size();
    }
}
