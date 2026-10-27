package lld.m08.threadslifecycleandtheexecutionmodel.demo;

/**
 * A deliberately broken counter used to show a lost update.
 *
 * <p>Thread safety: NOT thread-safe. {@code value} is a plain field with no guard, so concurrent
 * use contains a data race as well as a read-modify-write race. The hook runs between the read and
 * the write so a test can force the bad interleaving instead of hoping for it.
 */
public final class UnsafeCounter {
    private final Runnable betweenReadAndWrite;
    private int value;

    public UnsafeCounter(Runnable betweenReadAndWrite) {
        this.betweenReadAndWrite = betweenReadAndWrite;
    }

    public void increment() {
        int observed = value;
        betweenReadAndWrite.run();
        value = observed + 1;
    }

    /** Only meaningful after every incrementing thread has been joined. */
    public int value() {
        return value;
    }
}
