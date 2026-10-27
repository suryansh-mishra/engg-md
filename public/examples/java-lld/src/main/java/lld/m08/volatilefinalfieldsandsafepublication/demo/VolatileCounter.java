package lld.m08.volatilefinalfieldsandsafepublication.demo;

/**
 * Broken on purpose: {@code volatile} makes each read and each write of {@code value} atomic and
 * ordered, but {@code value++} is a read followed by a write. Two threads can read the same
 * value.
 *
 * <p>Thread safety: NOT thread-safe for increments. Reads and single writes are fine.
 */
public final class VolatileCounter {
    private final Runnable betweenReadAndWrite;
    private volatile int value;

    public VolatileCounter(Runnable betweenReadAndWrite) {
        this.betweenReadAndWrite = betweenReadAndWrite;
    }

    public void increment() {
        int observed = value;
        betweenReadAndWrite.run();
        value = observed + 1;
    }

    public int get() {
        return value;
    }
}
