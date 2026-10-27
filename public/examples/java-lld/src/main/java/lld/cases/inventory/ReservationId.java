package lld.cases.inventory;

/** Opaque identity of one reservation. Immutable value. */
public record ReservationId(long value) {
    public ReservationId {
        if (value <= 0) {
            throw new IllegalArgumentException("reservation id must be positive: " + value);
        }
    }
}
