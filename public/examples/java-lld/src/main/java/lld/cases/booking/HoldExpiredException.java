package lld.cases.booking;

/** Confirm arrived at or after the hold deadline. The hold has been moved to EXPIRED and the slot freed. */
public final class HoldExpiredException extends BookingStateException {
    public HoldExpiredException(BookingId id) {
        super(id, BookingStatus.EXPIRED, "confirm");
    }
}
