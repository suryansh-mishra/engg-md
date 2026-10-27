package lld.m05.liskovispandbehavioralcontracts.demo;

import java.util.Optional;

/** The fat alternative: one interface for every capability, with some marked "optional". */
public interface FatStore<K, V> {
    Optional<V> find(K key);

    void register(K key, V value);

    void remove(K key);
}
