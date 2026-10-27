package lld.cases.cache;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * A bounded, strict-LRU, expire-after-write cache with single-flight loading.
 *
 * <p>Guarantees (one JVM, all of them while holding {@code lock}): size never exceeds {@code maxEntries}; an entry is
 * never returned once {@code now - written >= ttl}; reads that hit move the entry to most-recently-used; at most one
 * loader runs per key at a time. Reads do NOT extend an entry's lifetime (expire-after-write, not after-access).
 *
 * <p>Concurrency: one {@link ReentrantLock} guards the access-ordered {@link LinkedHashMap} (whose {@code get} is a
 * structural modification) and the in-flight table. The loader and every {@link CacheEvents} callback run outside the
 * lock, so a slow or failing loader cannot stall other keys. Followers of a load wait on the leader's future without
 * a timeout: a loader that never returns blocks its followers (bound the loader, not the cache).
 *
 * <p>Failure policy: a loader failure is not cached; leader and followers all observe it, the next call retries.
 * A loader returning {@code null} is a failure. {@link #invalidate} and {@link #put} during a load stop that load
 * from inserting its (possibly stale) result; waiting followers still receive the value they waited for.
 */
public final class BoundedCache<K, V> {
    private record Entry<V>(V value, long writtenNanos) { }

    private static final class Flight<V> {
        final CompletableFuture<V> future = new CompletableFuture<>();
    }

    private record Eviction<K>(K key, CacheEvents.EvictionReason reason) { }

    private final int maxEntries;
    private final long ttlNanos;
    private final Ticker ticker;
    private final CacheEvents<K> events;
    private final ReentrantLock lock = new ReentrantLock();
    private final LinkedHashMap<K, Entry<V>> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<K, Flight<V>> inFlight = new HashMap<>();
    private long hits;
    private long misses;
    private long loads;
    private long loadFailures;
    private long capacityEvictions;
    private long expirations;
    private long invalidations;

    public BoundedCache(int maxEntries, long ttlNanos, Ticker ticker, CacheEvents<K> events) {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be >= 1");
        }
        if (ttlNanos < 1) {
            throw new IllegalArgumentException("ttlNanos must be >= 1");
        }
        this.maxEntries = maxEntries;
        this.ttlNanos = ttlNanos;
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.events = Objects.requireNonNull(events, "events");
    }

    /** The live value or null. A hit becomes most-recently-used; an expired entry is removed. */
    public V getIfPresent(K key) {
        List<Eviction<K>> evictions = new ArrayList<>(1);
        V result;
        lock.lock();
        try {
            result = lookupLocked(key, evictions);
            if (result == null) {
                misses++;
            } else {
                hits++;
            }
        } finally {
            lock.unlock();
        }
        fire(evictions);
        return result;
    }

    /** Stores a value as the newest entry, evicting the least recently used on overflow. */
    public void put(K key, V value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        List<Eviction<K>> evictions = new ArrayList<>(2);
        lock.lock();
        try {
            inFlight.remove(key);
            insertLocked(key, value, evictions);
        } finally {
            lock.unlock();
        }
        fire(evictions);
    }

    /**
     * Returns the cached value, or runs {@code loader} once for all concurrent callers of the same key.
     *
     * @throws CacheLoadException if the load failed, returned null, or this thread was interrupted while waiting
     */
    public V getOrCompute(K key, Function<? super K, ? extends V> loader) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(loader, "loader");
        List<Eviction<K>> evictions = new ArrayList<>(1);
        Flight<V> flight = null;
        V cached;
        boolean leader = false;
        lock.lock();
        try {
            cached = lookupLocked(key, evictions);
            if (cached != null) {
                hits++;
            } else {
                misses++;
                flight = inFlight.get(key);
                if (flight == null) {
                    flight = new Flight<>();
                    inFlight.put(key, flight);
                    leader = true;
                }
            }
        } finally {
            lock.unlock();
        }
        fire(evictions);
        if (cached != null) {
            return cached;
        }
        if (!leader) {
            events.followerJoined(key);
            return await(key, flight);
        }
        return lead(key, flight, loader);
    }

    /** Removes the entry and prevents any load now in flight for the key from inserting its result. */
    public boolean invalidate(K key) {
        List<Eviction<K>> evictions = new ArrayList<>(1);
        boolean removed;
        lock.lock();
        try {
            inFlight.remove(key);
            removed = entries.remove(key) != null;
            if (removed) {
                invalidations++;
                evictions.add(new Eviction<>(key, CacheEvents.EvictionReason.INVALIDATED));
            }
        } finally {
            lock.unlock();
        }
        fire(evictions);
        return removed;
    }

    /** Removes every expired entry; O(n). Optional: expiry is also enforced lazily on access. */
    public int purgeExpired() {
        List<Eviction<K>> evictions = new ArrayList<>();
        lock.lock();
        try {
            long now = ticker.nanos();
            var iterator = entries.entrySet().iterator();
            while (iterator.hasNext()) {
                var next = iterator.next();
                if (isExpired(next.getValue(), now)) {
                    iterator.remove();
                    expirations++;
                    evictions.add(new Eviction<>(next.getKey(), CacheEvents.EvictionReason.EXPIRED));
                }
            }
        } finally {
            lock.unlock();
        }
        fire(evictions);
        return evictions.size();
    }

    public int size() {
        lock.lock();
        try {
            return entries.size();
        } finally {
            lock.unlock();
        }
    }

    /** Keys from least to most recently used; for observability and tests. */
    public List<K> keysLeastRecentFirst() {
        lock.lock();
        try {
            return new ArrayList<>(entries.keySet());
        } finally {
            lock.unlock();
        }
    }

    /** Number of keys with a load in flight; zero when the cache is idle. */
    public int inFlightCount() {
        lock.lock();
        try {
            return inFlight.size();
        } finally {
            lock.unlock();
        }
    }

    public CacheStats stats() {
        lock.lock();
        try {
            return new CacheStats(hits, misses, loads, loadFailures, capacityEvictions, expirations, invalidations);
        } finally {
            lock.unlock();
        }
    }

    private V lead(K key, Flight<V> flight, Function<? super K, ? extends V> loader) {
        events.loadStarted(key);
        V value = null;
        Throwable failure = null;
        try {
            value = loader.apply(key);
            if (value == null) {
                failure = new NullPointerException("loader returned null");
            }
        } catch (Throwable t) {
            failure = t;
        }
        List<Eviction<K>> evictions = new ArrayList<>(2);
        lock.lock();
        try {
            // The in-flight entry is removed on every path, including Errors, so the key can never stay stuck.
            boolean current = inFlight.remove(key, flight);
            if (failure == null) {
                loads++;
                if (current) {
                    insertLocked(key, value, evictions);
                }
            } else {
                loadFailures++;
            }
        } finally {
            lock.unlock();
        }
        if (failure == null) {
            flight.future.complete(value);
        } else {
            flight.future.completeExceptionally(failure);
        }
        fire(evictions);
        events.loadFinished(key, failure == null);
        if (failure == null) {
            return value;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new CacheLoadException(key, "load failed", failure);
    }

    private V await(K key, Flight<V> flight) {
        try {
            return flight.future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CacheLoadException(key, "interrupted while waiting for load", e);
        } catch (ExecutionException e) {
            throw new CacheLoadException(key, "load failed", e.getCause());
        }
    }

    private V lookupLocked(K key, List<Eviction<K>> evictions) {
        Entry<V> entry = entries.get(key);
        if (entry == null) {
            return null;
        }
        if (isExpired(entry, ticker.nanos())) {
            entries.remove(key);
            expirations++;
            evictions.add(new Eviction<>(key, CacheEvents.EvictionReason.EXPIRED));
            return null;
        }
        return entry.value();
    }

    private void insertLocked(K key, V value, List<Eviction<K>> evictions) {
        entries.put(key, new Entry<>(value, ticker.nanos()));
        while (entries.size() > maxEntries) {
            var eldest = entries.entrySet().iterator();
            K evictedKey = eldest.next().getKey();
            eldest.remove();
            capacityEvictions++;
            evictions.add(new Eviction<>(evictedKey, CacheEvents.EvictionReason.CAPACITY));
        }
    }

    private boolean isExpired(Entry<V> entry, long now) {
        return now - entry.writtenNanos() >= ttlNanos;
    }

    private void fire(List<Eviction<K>> evictions) {
        for (Eviction<K> eviction : evictions) {
            events.evicted(eviction.key(), eviction.reason());
        }
    }
}
