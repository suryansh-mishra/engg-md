package lld.m05.liskovispandbehavioralcontracts;

/** Write role, a separate interface so read-only implementations never have to fake it. */
public interface Registry<K, V> extends Lookup<K, V> {
    /** @throws IllegalStateException if the key is already registered; the old value is kept. */
    void register(K key, V value);
}
