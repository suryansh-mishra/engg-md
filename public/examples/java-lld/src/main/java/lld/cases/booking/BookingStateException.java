package lld.cases.booking;

/** The requested transition is illegal from the entry's current status. */
public class BookingStateException extends BookingException {
    private final BookingStatus status;

    public BookingStateException(BookingId id, BookingStatus status, String attempted) {
        super("cannot " + attempted + " " + id.value() + " in status " + status);
        this.status = status;
    }

    public BookingStatus status() {
        return status;
    }
}
