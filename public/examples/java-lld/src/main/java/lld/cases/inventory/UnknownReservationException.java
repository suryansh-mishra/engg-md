package lld.cases.inventory;

public final class UnknownReservationException extends InventoryException {
    public UnknownReservationException(ReservationId id) {
        super("unknown reservation: " + id.value());
    }
}
