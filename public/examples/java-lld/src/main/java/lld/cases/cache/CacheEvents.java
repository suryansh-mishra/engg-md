package lld.cases.cache;

/**
 * Observer called OUTSIDE the cache lock, after the state change it reports. Used for metrics and for deterministic
 * tests. Implementations should be quick and must not throw; an exception propagates to the calling thread after the
 * cache state is already consistent.
 */
public interface CacheEvents<K> {
    enum EvictionReason { CAPACITY, EXPIRED, INVALIDATED }

    CacheEvents<Object> NONE = new CacheEvents<>() { };

    @SuppressWarnings("unchecked")
    static <K> CacheEvents<K> none() {
        return (CacheEvents<K>) NONE;
    }

    default void loadStarted(K key) { }

    default void followerJoined(K key) { }

    default void loadFinished(K key, boolean success) { }

    default void evicted(K key, EvictionReason reason) { }
}
