package lld.cases.inventory;

/** Base type for checked-by-convention business failures of the inventory service. */
public class InventoryException extends RuntimeException {
    public InventoryException(String message) {
        super(message);
    }
}
