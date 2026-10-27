package lld.m01.counter;

/**
 * A counter that stays within {@code [0, limit]}.
 *
 * <p>Every rejected change leaves the value untouched (the operation is failure-atomic).
 * <strong>Not thread-safe</strong>: it is a plain mutable object meant to be confined to
 * one thread, which keeps the first testing lesson free of concurrency.
 */
public final class Counter {

    private final int initial;
    private final int limit;
    private int value;

    public Counter(int initial, int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive: " + limit);
        }
        if (initial < 0 || initial > limit) {
            throw new IllegalArgumentException("initial must be in [0, " + limit + "]: " + initial);
        }
        this.initial = initial;
        this.limit = limit;
        this.value = initial;
    }

    public int value() {
        return value;
    }

    public void increment() {
        add(1);
    }

    public void decrement() {
        add(-1);
    }

    /**
     * Adds {@code delta}, which may be negative.
     *
     * @throws IllegalStateException if the result would leave {@code [0, limit]}; the value
     *     is unchanged in that case
     */
    public void add(int delta) {
        // long arithmetic: value + delta cannot overflow because both are int-sized
        long result = (long) value + delta;
        if (result < 0 || result > limit) {
            throw new IllegalStateException(
                    "value " + value + " + " + delta + " is outside [0, " + limit + "]");
        }
        value = (int) result;
    }

    public void reset() {
        value = initial;
    }
}
