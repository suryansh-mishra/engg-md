package lld.m08.atomicscasandretryloops.demo;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Broken on purpose: each field is atomic, the pair is not. A shift updates {@code low} and then
 * {@code high}; a reader between the two writes sees {@code low > high}.
 *
 * <p>Thread safety: each field is individually thread-safe; the invariant {@code low <= high}
 * is NOT preserved for readers.
 */
public final class TwoAtomicsInterval {
    private final AtomicInteger low;
    private final AtomicInteger high;
    private final Runnable betweenWrites;

    public TwoAtomicsInterval(int low, int high, Runnable betweenWrites) {
        this.low = new AtomicInteger(low);
        this.high = new AtomicInteger(high);
        this.betweenWrites = betweenWrites;
    }

    public void shiftUp(int delta) {
        low.addAndGet(delta);
        betweenWrites.run();
        high.addAndGet(delta);
    }

    public int low() {
        return low.get();
    }

    public int high() {
        return high.get();
    }
}
