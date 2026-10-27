package lld.m05.liskovispandbehavioralcontracts.demo;

import java.util.Map;
import java.util.Optional;

/** Honours only part of FatStore: the type says it can register, the object says it cannot. */
public final class ReadOnlyFatStore<K, V> implements FatStore<K, V> {
    private final Map<K, V> entries;

    public ReadOnlyFatStore(Map<K, V> entries) {
        this.entries = Map.copyOf(entries);
    }

    @Override
    public Optional<V> find(K key) {
        return Optional.ofNullable(entries.get(key));
    }

    @Override
    public void register(K key, V value) {
        throw new UnsupportedOperationException("read-only");
    }

    @Override
    public void remove(K key) {
        throw new UnsupportedOperationException("read-only");
    }
}
