package lld.m08.atomicscasandretryloops;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tracks the smallest and largest value seen, as one immutable pair behind one
 * {@link AtomicReference}, so the invariant {@code min <= max} can never be observed broken.
 *
 * <p>The update function passed to the compare-and-set loop is pure: it reads only its argument
 * and returns a new {@link Range}, so re-running it after a failed attempt is harmless. The
 * retry loop is lock-free, not wait-free: a thread retries only because another thread's update
 * succeeded.
 *
 * <p>Thread safety: thread-safe; {@link #range()} returns an immutable snapshot.
 */
public final class RangeTracker {
    /** Immutable pair; the constructor enforces the invariant. */
    public record Range(int min, int max) {
        public Range {
            if (min > max) {
                throw new IllegalArgumentException("min > max");
            }
        }

        Range include(int value) {
            if (value >= min && value <= max) {
                return this;
            }
            return new Range(Math.min(min, value), Math.max(max, value));
        }
    }

    private final AtomicReference<Range> ref;
    private final AtomicInteger failedAttempts = new AtomicInteger();

    public RangeTracker(int first) {
        this.ref = new AtomicReference<>(new Range(first, first));
    }

    /** Explicit loop, returning how many attempts were needed (1 means no interference). */
    public int record(int value) {
        int attempts = 0;
        while (true) {
            attempts++;
            Range current = ref.get();
            Range next = current.include(value);
            if (next == current || ref.compareAndSet(current, next)) {
                return attempts;
            }
            failedAttempts.incrementAndGet();
        }
    }

    public Range range() {
        return ref.get();
    }

    public int failedAttempts() {
        return failedAttempts.get();
    }
}
