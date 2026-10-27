package lld.m05.liskovispandbehavioralcontracts;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Mutable registry. Thread safety: none; confine to one thread or guard externally. */
public final class MapRegistry<K, V> implements Registry<K, V> {
    private final Map<K, V> entries = new HashMap<>();

    @Override
    public void register(K key, V value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        if (entries.putIfAbsent(key, value) != null) {
            throw new IllegalStateException("already registered: " + key);
        }
    }

    @Override
    public Optional<V> find(K key) {
        return Optional.ofNullable(entries.get(key));
    }
}
