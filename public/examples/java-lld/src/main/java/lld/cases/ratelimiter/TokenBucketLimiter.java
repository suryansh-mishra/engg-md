package lld.cases.ratelimiter;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Per-key token bucket in integer arithmetic with lazy refill and a hard bound on the number of tracked keys.
 *
 * <p>Model: a bucket holds at most {@code capacity} tokens and gains {@code refillTokens} every {@code refillPeriodNanos}.
 * Nothing runs in the background: on each call the elapsed whole periods since the bucket's {@code lastRefill} are
 * converted to tokens and the leftover fraction of a period is kept (the bucket's clock advances only by whole periods),
 * so rounding never loses or invents tokens. Tokens enter a bucket only through refill, so a key whose bucket
 * started full at tick t0 has been admitted at most {@code capacity + refillTokens * floor((t - t0) / period)} permits
 * by tick t.
 *
 * <p>Overflow: elapsed time is a difference of two monotonic readings (correct across tick wraparound). Refill never
 * multiplies unchecked: if the elapsed periods would fill the bucket the result saturates to {@code capacity}, otherwise
 * the product is strictly smaller than the remaining headroom and cannot overflow.
 *
 * <p>Concurrency: each key's state is an immutable {@code Bucket} in an {@link AtomicReference}, updated by a
 * compare-and-set loop; no lock is held while computing. The key table is a {@link ConcurrentHashMap} whose size is
 * bounded by an {@link AtomicInteger} reserved before insertion. A bucket may be evicted only when it would be full at
 * the current tick (indistinguishable from a fresh bucket), so eviction never grants tokens back to an active, partly
 * drained key. When no bucket can be evicted, a new key gets {@link TooManyKeysException}.
 */
public final class TokenBucketLimiter<K> {
    private record Bucket(long tokens, long lastRefill, boolean evicted) { }

    private static final class Entry {
        final AtomicReference<Bucket> state;

        Entry(Bucket initial) {
            this.state = new AtomicReference<>(initial);
        }
    }

    private final long capacity;
    private final long refillTokens;
    private final long refillPeriodNanos;
    private final int maxKeys;
    private final Ticker ticker;
    private final ConcurrentHashMap<K, Entry> entries = new ConcurrentHashMap<>();
    private final AtomicInteger reservedKeys = new AtomicInteger();

    public TokenBucketLimiter(long capacity, long refillTokens, long refillPeriodNanos, int maxKeys, Ticker ticker) {
        if (capacity < 1 || refillTokens < 1 || refillPeriodNanos < 1 || maxKeys < 1) {
            throw new IllegalArgumentException("capacity, refillTokens, refillPeriodNanos and maxKeys must be >= 1");
        }
        this.capacity = capacity;
        this.refillTokens = refillTokens;
        this.refillPeriodNanos = refillPeriodNanos;
        this.maxKeys = maxKeys;
        this.ticker = Objects.requireNonNull(ticker, "ticker");
    }

    public Decision tryAcquire(K key) {
        return tryAcquire(key, 1);
    }

    /**
     * Atomically takes {@code permits} tokens or none.
     *
     * @throws IllegalArgumentException if permits is outside 1..capacity (such a request could never succeed)
     * @throws TooManyKeysException if the key is new and the table is full of active buckets
     */
    public Decision tryAcquire(K key, long permits) {
        Objects.requireNonNull(key, "key");
        if (permits < 1 || permits > capacity) {
            throw new IllegalArgumentException("permits must be in 1.." + capacity + ": " + permits);
        }
        long now = ticker.nanos();
        while (true) {
            Entry entry = entries.get(key);
            if (entry == null) {
                entry = admit(key, now);
            }
            Bucket current = entry.state.get();
            if (current.evicted()) {
                release(key, entry);
                continue;
            }
            Bucket refilled = refill(current, now);
            if (refilled.tokens() >= permits) {
                // A full bucket has no refill debt: its clock restarts at the first consumption.
                long clock = refilled.tokens() == capacity ? now : refilled.lastRefill();
                Bucket next = new Bucket(refilled.tokens() - permits, clock, false);
                if (entry.state.compareAndSet(current, next)) {
                    return new Decision(true, next.tokens(), 0);
                }
            } else {
                // Nothing is written on a denial: the next call recomputes the same refill from the same state.
                return new Decision(false, refilled.tokens(), retryAfter(refilled, permits, now));
            }
        }
    }

    /** Number of keys currently tracked; never exceeds {@code maxKeys}. */
    public int trackedKeys() {
        return entries.size();
    }

    Bucket refill(Bucket bucket, long now) {
        long elapsed = now - bucket.lastRefill();
        if (elapsed < refillPeriodNanos) {
            // Includes a negative difference (a ticker that went backwards): treat as no time passed.
            return bucket;
        }
        long periods = elapsed / refillPeriodNanos;
        long headroom = capacity - bucket.tokens();
        long periodsToFill = headroom / refillTokens + (headroom % refillTokens == 0 ? 0 : 1);
        if (periods >= periodsToFill) {
            return new Bucket(capacity, now, false);
        }
        return new Bucket(bucket.tokens() + periods * refillTokens, bucket.lastRefill() + periods * refillPeriodNanos, false);
    }

    private long retryAfter(Bucket refilled, long permits, long now) {
        long missing = permits - refilled.tokens();
        long periodsNeeded = missing / refillTokens + (missing % refillTokens == 0 ? 0 : 1);
        long elapsedInPeriod = Math.max(0, now - refilled.lastRefill());
        try {
            return Math.multiplyExact(periodsNeeded, refillPeriodNanos) - elapsedInPeriod;
        } catch (ArithmeticException tooLarge) {
            return Long.MAX_VALUE;
        }
    }

    private Entry admit(K key, long now) {
        while (true) {
            Entry existing = entries.get(key);
            if (existing != null) {
                return existing;
            }
            int reserved = reservedKeys.get();
            if (reserved >= maxKeys) {
                // Reservations can briefly exceed the map size (a racing insert or a removal not yet released);
                // only a map that is genuinely full of un-evictable buckets fails closed.
                if (!evictOneFullBucket(now) && entries.get(key) == null && entries.size() >= maxKeys) {
                    throw new TooManyKeysException(maxKeys);
                }
                Thread.onSpinWait();
                continue;
            }
            if (reservedKeys.compareAndSet(reserved, reserved + 1)) {
                Entry fresh = new Entry(new Bucket(capacity, now, false));
                Entry raced = entries.putIfAbsent(key, fresh);
                if (raced != null) {
                    reservedKeys.decrementAndGet();
                    return raced;
                }
                return fresh;
            }
        }
    }

    private boolean evictOneFullBucket(long now) {
        for (Map.Entry<K, Entry> candidate : entries.entrySet()) {
            Entry entry = candidate.getValue();
            Bucket current = entry.state.get();
            if (current.evicted() || refill(current, now).tokens() < capacity) {
                continue;
            }
            if (entry.state.compareAndSet(current, new Bucket(current.tokens(), current.lastRefill(), true))) {
                release(candidate.getKey(), entry);
                return true;
            }
        }
        return false;
    }

    /** Idempotent: whoever removes the entry from the map returns its reservation, exactly once. */
    private void release(K key, Entry entry) {
        if (entries.remove(key, entry)) {
            reservedKeys.decrementAndGet();
        }
    }
}
