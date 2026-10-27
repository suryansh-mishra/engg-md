package lld.cases.booking;

/**
 * HELD -> CONFIRMED -> CANCELLED, or HELD -> RELEASED, or HELD -> EXPIRED. Only HELD and CONFIRMED block other
 * requests for the same resource.
 */
public enum BookingStatus {
    HELD,
    CONFIRMED,
    CANCELLED,
    RELEASED,
    EXPIRED;

    public boolean blocks() {
        return this == HELD || this == CONFIRMED;
    }
}
