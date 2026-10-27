package lld.m11.conditionalupdatesversioningandlocks;

import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Optimistic read-modify-write with a hard attempt limit. The whole transform is re-run on fresh data after
 * every lost race (never patched with stale data), the loop is bounded, and exhaustion is an explicit failure.
 * No sleeping: this simulation has no real contention window to back off from.
 */
public final class RetryingUpdater {

    /** Thrown when every attempt lost a race. The caller decides whether to surface it or retry later. */
    public static final class RetriesExhaustedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public RetriesExhaustedException(String key, int attempts) {
            super("gave up on " + key + " after " + attempts + " conflicting attempts");
        }
    }

    private final int maxAttempts;

    public RetryingUpdater(int maxAttempts) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
        this.maxAttempts = maxAttempts;
    }

    /** @return number of attempts used (1 means no conflict) */
    public <K, V> int update(VersionedStore<K, V> store, K key, UnaryOperator<V> transform) {
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(transform, "transform");
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            Versioned<V> current = store.get(key).orElseThrow(() -> new IllegalArgumentException("no such key: " + key));
            V next = transform.apply(current.value());
            if (store.compareAndSet(key, current.version(), next).isPresent()) {
                return attempt;
            }
        }
        throw new RetriesExhaustedException(String.valueOf(key), maxAttempts);
    }
}
