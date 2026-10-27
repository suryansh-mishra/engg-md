package lld.cases.cache.demo;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Deliberately flawed teaching example: it runs the caller's loader while holding the cache's monitor, so one slow
 * load blocks every other key (and a loader that re-enters the cache can deadlock). No bound, no TTL. Do not copy.
 */
public final class LoaderUnderLockCache<K, V> {
    private final Map<K, V> map = new HashMap<>();

    public synchronized V get(K key, Function<K, V> loader) {
        V value = map.get(key);
        if (value == null) {
            value = loader.apply(key);
            map.put(key, value);
        }
        return value;
    }
}
