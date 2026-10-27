package lld.cases.ratelimiter.demo;

import java.util.function.LongSupplier;

/**
 * Deliberately flawed teaching example: a token bucket driven by wall-clock milliseconds with no clamp on elapsed time,
 * a non-atomic read-modify-write, and floating-free but unchecked arithmetic. A wall clock that steps backwards makes
 * elapsed time negative, which drains tokens and locks the key out until real time catches up. Do not copy.
 */
public final class WallClockBucket {
    private final long capacity;
    private final long tokensPerMilli;
    private final LongSupplier wallMillis;
    private long tokens;
    private long last;

    public WallClockBucket(long capacity, long tokensPerMilli, LongSupplier wallMillis) {
        this.capacity = capacity;
        this.tokensPerMilli = tokensPerMilli;
        this.wallMillis = wallMillis;
        this.tokens = capacity;
        this.last = wallMillis.getAsLong();
    }

    public synchronized boolean tryAcquire() {
        long now = wallMillis.getAsLong();
        tokens = Math.min(capacity, tokens + (now - last) * tokensPerMilli);
        last = now;
        if (tokens < 1) {
            return false;
        }
        tokens--;
        return true;
    }

    public synchronized long tokens() {
        return tokens;
    }
}
