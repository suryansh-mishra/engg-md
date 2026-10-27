package lld.m09.reviewingaconcurrentdesign;

import java.util.function.LongSupplier;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel.Level;

/**
 * A token-bucket rate limiter with an injected monotonic clock.
 *
 * <p>Invariant, guarded by {@code this}: {@code 0 <= tokens <= capacity}, and {@code lastRefill}
 * is never ahead of the clock. The check ("is there a token?"), the refill and the decrement all
 * happen inside one critical section, so two callers can never spend the same token. A bucket
 * that is already full does not bank elapsed time.
 *
 * <p>Thread safety: thread-safe. The clock must be monotonic ({@code System::nanoTime} in
 * production, a fake in tests).
 */
@SafetyLevel(Level.THREAD_SAFE)
public final class TokenBucket {
    private final long capacity;
    private final long nanosPerToken;
    private final LongSupplier nanoClock;
    private long tokens;
    private long lastRefill;

    public TokenBucket(long capacity, long nanosPerToken, LongSupplier nanoClock) {
        if (capacity <= 0 || nanosPerToken <= 0) {
            throw new IllegalArgumentException("capacity and nanosPerToken must be positive");
        }
        this.capacity = capacity;
        this.nanosPerToken = nanosPerToken;
        this.nanoClock = nanoClock;
        this.tokens = capacity;
        this.lastRefill = nanoClock.getAsLong();
    }

    public synchronized boolean tryAcquire() {
        refill();
        if (tokens > 0) {
            tokens--;
            return true;
        }
        return false;
    }

    private void refill() {
        long now = nanoClock.getAsLong();
        long added = (now - lastRefill) / nanosPerToken;
        if (added > 0) {
            tokens = Math.min(capacity, tokens + added);
            lastRefill = tokens == capacity ? now : lastRefill + added * nanosPerToken;
        }
    }
}
