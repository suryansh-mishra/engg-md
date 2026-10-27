package lld.m08.raceconditionscheckthenactandreadmodifywrite;

/**
 * Counter whose increment is one critical section.
 *
 * <p>Thread safety: thread-safe; all access is guarded by {@code this}.
 */
public final class SafeCounter {
    private int value;

    public synchronized int incrementAndGet() {
        value++;
        return value;
    }

    public synchronized int get() {
        return value;
    }
}
