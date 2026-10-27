package lld.m05.liskovispandbehavioralcontracts;

import java.util.Map;
import java.util.Optional;

/** Immutable snapshot that offers only the read role; it has no write method to fake. */
public final class FrozenLookup<K, V> implements Lookup<K, V> {
    private final Map<K, V> entries;

    public FrozenLookup(Map<K, V> entries) {
        this.entries = Map.copyOf(entries);
    }

    @Override
    public Optional<V> find(K key) {
        return Optional.ofNullable(entries.get(key));
    }
}
