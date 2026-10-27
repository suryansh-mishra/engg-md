package lld.m05.liskovispandbehavioralcontracts;

import java.util.Optional;

/** Narrow read role: a client that only looks things up depends on nothing else. */
public interface Lookup<K, V> {
    Optional<V> find(K key);
}
