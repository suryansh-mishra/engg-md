package lld.cases.booking;

/** Identity of a hold and of the booking it becomes. The id is a bearer capability: whoever holds it may confirm. */
public record BookingId(long value) {
    public BookingId {
        if (value <= 0) {
            throw new IllegalArgumentException("booking id must be positive: " + value);
        }
    }
}
