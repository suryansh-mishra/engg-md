package lld.cases.inventory;

/** The requested transition is illegal from the reservation's current status. */
public class ReservationStateException extends InventoryException {
    private final ReservationStatus status;

    public ReservationStateException(ReservationId id, ReservationStatus status, String attempted) {
        super("cannot " + attempted + " reservation " + id.value() + " in status " + status);
        this.status = status;
    }

    public ReservationStatus status() {
        return status;
    }
}
