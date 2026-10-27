package lld.m10.propertybasedtestsforinvariants;

/**
 * A reservation counter with the invariant {@code 0 <= held <= capacity} and
 * {@code held + available == capacity}.
 *
 * <p>{@code reserve} is all-or-nothing: it either takes the whole quantity or changes nothing.
 * {@code release} of more than is held is a caller bug and throws without changing state.
 *
 * <p>Thread safety: NOT thread-safe; used by single-threaded property tests.
 */
public final class ReservationLedger {
    private final int capacity;
    private int held;

    public ReservationLedger(int capacity) {
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must not be negative");
        }
        this.capacity = capacity;
    }

    public boolean reserve(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        if (held + quantity > capacity) {
            return false;
        }
        held += quantity;
        return true;
    }

    public void release(int quantity) {
        if (quantity <= 0 || quantity > held) {
            throw new IllegalArgumentException("cannot release " + quantity + " when " + held + " held");
        }
        held -= quantity;
    }

    public int held() {
        return held;
    }

    public int available() {
        return capacity - held;
    }

    public int capacity() {
        return capacity;
    }
}
