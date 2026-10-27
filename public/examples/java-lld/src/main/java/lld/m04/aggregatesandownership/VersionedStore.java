package lld.m04.aggregatesandownership;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * In-memory stand-in for a repository with optimistic concurrency. It stores copies, so a
 * loaded aggregate is private to its caller until saved, and it rejects a save whose
 * expected version is no longer current.
 *
 * <p>Thread safety: all methods are synchronized; the aggregates it stores are not shared.
 */
public final class VersionedStore<K, V> {

    public record Loaded<V>(V value, long version) {
    }

    public static final class StaleVersionException extends RuntimeException {
        public StaleVersionException(Object key, long expected, long actual) {
            super("stale write for " + key + ": expected version " + expected + " but found " + actual);
        }
    }

    private record Entry<V>(V value, long version) {
    }

    private final Map<K, Entry<V>> entries = new HashMap<>();
    private final UnaryOperator<V> copier;

    public VersionedStore(UnaryOperator<V> copier) {
        this.copier = Objects.requireNonNull(copier, "copier");
    }

    /** Insert a new aggregate at version 1. */
    public synchronized void create(K key, V value) {
        if (entries.containsKey(key)) {
            throw new IllegalStateException("already exists: " + key);
        }
        entries.put(key, new Entry<>(copier.apply(value), 1));
    }

    public synchronized Loaded<V> load(K key) {
        Entry<V> entry = entries.get(key);
        if (entry == null) {
            throw new IllegalArgumentException("unknown: " + key);
        }
        return new Loaded<>(copier.apply(entry.value()), entry.version());
    }

    public synchronized void save(K key, V value, long expectedVersion) {
        Entry<V> entry = entries.get(key);
        if (entry == null) {
            throw new IllegalArgumentException("unknown: " + key);
        }
        if (entry.version() != expectedVersion) {
            throw new StaleVersionException(key, expectedVersion, entry.version());
        }
        entries.put(key, new Entry<>(copier.apply(value), expectedVersion + 1));
    }
}
