package lld.cases.booking;

public final class UnknownBookingException extends BookingException {
    public UnknownBookingException(BookingId id) {
        super("unknown booking or hold: " + id.value());
    }
}
