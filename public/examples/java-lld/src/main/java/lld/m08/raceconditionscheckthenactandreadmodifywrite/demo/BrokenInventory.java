package lld.m08.raceconditionscheckthenactandreadmodifywrite.demo;

/**
 * Broken on purpose: every access to {@code available} is synchronized, yet the reservation is
 * wrong. The check and the update are two separate critical sections, so the program has no data
 * race but still has a race condition.
 *
 * <p>Thread safety: each method is individually thread-safe; {@link #reserve(int)} is not atomic.
 * The hook runs between the check and the act so tests can force the bad interleaving.
 */
public final class BrokenInventory {
    private final Runnable betweenCheckAndAct;
    private int available;

    public BrokenInventory(int initial, Runnable betweenCheckAndAct) {
        this.available = initial;
        this.betweenCheckAndAct = betweenCheckAndAct;
    }

    private synchronized int available() {
        return available;
    }

    private synchronized void take(int quantity) {
        available -= quantity;
    }

    public boolean reserve(int quantity) {
        if (available() >= quantity) {
            betweenCheckAndAct.run();
            take(quantity);
            return true;
        }
        return false;
    }

    public synchronized int remaining() {
        return available;
    }
}
