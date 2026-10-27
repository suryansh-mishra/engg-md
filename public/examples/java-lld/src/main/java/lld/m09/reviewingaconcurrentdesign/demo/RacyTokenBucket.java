package lld.m09.reviewingaconcurrentdesign.demo;

import java.util.concurrent.atomic.AtomicLong;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel.Level;

/**
 * Broken on purpose: an atomic counter does not make "check then decrement" atomic. Two callers
 * can both see a token and both spend it, and the count goes negative.
 */
@SafetyLevel(Level.NOT_THREAD_SAFE)
public final class RacyTokenBucket {
    private final AtomicLong tokens;
    private final Runnable betweenCheckAndSpend;

    public RacyTokenBucket(long capacity, Runnable betweenCheckAndSpend) {
        this.tokens = new AtomicLong(capacity);
        this.betweenCheckAndSpend = betweenCheckAndSpend;
    }

    public boolean tryAcquire() {
        if (tokens.get() > 0) {
            betweenCheckAndSpend.run();
            tokens.decrementAndGet();
            return true;
        }
        return false;
    }

    public long tokens() {
        return tokens.get();
    }
}
