package lld.cases.inventory;

/** One SKU and a strictly positive quantity. Immutable value. */
public record ReservationLine(String sku, int quantity) {
    public ReservationLine {
        if (sku == null || sku.isBlank()) {
            throw new IllegalArgumentException("sku must be non-blank");
        }
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive for " + sku + ": " + quantity);
        }
    }
}
