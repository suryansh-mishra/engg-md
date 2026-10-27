package lld.m08.raceconditionscheckthenactandreadmodifywrite.demo;

/**
 * Broken on purpose: a read-modify-write built from a synchronized getter and a synchronized
 * setter. Each call is atomic; the sequence is not.
 *
 * <p>Thread safety: {@code get} and {@code set} are thread-safe, {@link #increment()} is not
 * atomic. The hook runs between the read and the write.
 */
public final class SplitLockCounter {
    private final Runnable betweenReadAndWrite;
    private int value;

    public SplitLockCounter(Runnable betweenReadAndWrite) {
        this.betweenReadAndWrite = betweenReadAndWrite;
    }

    public synchronized int get() {
        return value;
    }

    public synchronized void set(int newValue) {
        value = newValue;
    }

    public void increment() {
        int observed = get();
        betweenReadAndWrite.run();
        set(observed + 1);
    }
}
