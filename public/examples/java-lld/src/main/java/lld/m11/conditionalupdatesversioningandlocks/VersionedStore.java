package lld.m11.conditionalupdatesversioningandlocks;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * In-memory analogue of {@code UPDATE ... SET value = ?, version = version + 1 WHERE id = ? AND version = ?}
 * with a "rows affected" result. It models the contract (one atomic compare-and-set per key), not a database.
 * Thread-safe: each operation is a single atomic {@link ConcurrentHashMap} computation.
 */
public final class VersionedStore<K, V> {

    private final ConcurrentMap<K, Versioned<V>> rows = new ConcurrentHashMap<>();

    public Optional<Versioned<V>> get(K key) {
        return Optional.ofNullable(rows.get(Objects.requireNonNull(key, "key")));
    }

    /** Analogue of INSERT guarded by a PRIMARY KEY / UNIQUE constraint. */
    public Versioned<V> create(K key, V value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        Versioned<V> row = new Versioned<>(value, 1);
        if (rows.putIfAbsent(key, row) != null) {
            throw new DuplicateKeyException(String.valueOf(key));
        }
        return row;
    }

    /**
     * Writes {@code newValue} only if the row is still at {@code expectedVersion}.
     *
     * @return the new row, or empty when the row is missing or its version moved on (zero rows affected)
     */
    public Optional<Versioned<V>> compareAndSet(K key, long expectedVersion, V newValue) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(newValue, "newValue");
        Versioned<V>[] written = newHolder();
        rows.computeIfPresent(key, (k, current) -> {
            if (current.version() != expectedVersion) {
                return current;
            }
            written[0] = new Versioned<>(newValue, current.version() + 1);
            return written[0];
        });
        return Optional.ofNullable(written[0]);
    }

    /** Blind overwrite: the lost-update hazard. Kept so tests can demonstrate it. */
    public Versioned<V> unconditionalPut(K key, V newValue) {
        return rows.compute(key, (k, current) -> new Versioned<>(newValue, current == null ? 1 : current.version() + 1));
    }

    @SuppressWarnings("unchecked")
    private static <T> Versioned<T>[] newHolder() {
        return (Versioned<T>[]) new Versioned<?>[1];
    }

    public static final class DuplicateKeyException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public DuplicateKeyException(String key) {
            super("duplicate key: " + key);
        }
    }
}
