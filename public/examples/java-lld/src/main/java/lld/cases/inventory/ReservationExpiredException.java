package lld.cases.inventory;

/** Commit arrived at or after the deadline. The reservation has been moved to EXPIRED and its stock released. */
public final class ReservationExpiredException extends ReservationStateException {
    public ReservationExpiredException(ReservationId id) {
        super(id, ReservationStatus.EXPIRED, "commit");
    }
}
