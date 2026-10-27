package lld.m08.raceconditionscheckthenactandreadmodifywrite;

/**
 * Stock that can be reserved but never oversold.
 *
 * <p>Invariant: {@code 0 <= available <= initial}. Guarded by {@code this}.
 *
 * <p>Thread safety: thread-safe. The check and the update happen in one critical section, so
 * {@link #reserve(int)} is atomic with respect to every other method.
 */
public final class Inventory {
    private final int initial;
    private int available;

    public Inventory(int initial) {
        if (initial < 0) {
            throw new IllegalArgumentException("initial must not be negative: " + initial);
        }
        this.initial = initial;
        this.available = initial;
    }

    public synchronized boolean reserve(int quantity) {
        requirePositive(quantity);
        if (available < quantity) {
            return false;
        }
        available -= quantity;
        return true;
    }

    public synchronized void release(int quantity) {
        requirePositive(quantity);
        if (available + quantity > initial) {
            throw new IllegalStateException("releasing " + quantity + " would exceed the initial stock");
        }
        available += quantity;
    }

    public synchronized int available() {
        return available;
    }

    private static void requirePositive(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive: " + quantity);
        }
    }
}
