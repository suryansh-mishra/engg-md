package lld.m08.concurrentcollectionsandcompoundactions;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Two compound actions done the way {@link ConcurrentHashMap} intends them to be done.
 *
 * <p>Each map operation used here ({@code merge}, {@code computeIfAbsent}) is atomic for its key,
 * and its function runs at most once per call. The functions are short, pure with respect to the
 * map, and never call back into the same map: the Javadoc requires that a function not attempt to
 * update the map, and says other updates on the map may be blocked while it runs.
 *
 * <p>Thread safety: thread-safe. Null keys and values are rejected by the map itself.
 */
public final class CompoundActions {
    private CompoundActions() {}

    /** A word counter whose increment is a single atomic {@code merge}. */
    public static final class WordCounts {
        private final Map<String, Integer> counts = new ConcurrentHashMap<>();

        public void count(String word) {
            counts.merge(word, 1, Integer::sum);
        }

        public int get(String word) {
            return counts.getOrDefault(word, 0);
        }

        /** Sum of all counts; exact only when no writer is running. */
        public int totalWhenQuiescent() {
            return counts.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    /** Create-once registry: the factory runs under the map's per-key atomicity. */
    public static final class Registry<K, V> {
        private final Map<K, V> entries = new ConcurrentHashMap<>();
        private final Function<K, V> factory;

        public Registry(Function<K, V> factory) {
            this.factory = Objects.requireNonNull(factory, "factory");
        }

        public V getOrCreate(K key) {
            return entries.computeIfAbsent(key, factory);
        }

        public boolean contains(K key) {
            return entries.containsKey(key);
        }
    }
}
