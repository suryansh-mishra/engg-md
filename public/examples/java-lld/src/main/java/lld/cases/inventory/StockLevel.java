package lld.cases.inventory;

/** Snapshot of one SKU. {@code available = onHand - reserved} by definition. */
public record StockLevel(int onHand, int reserved) {
    public StockLevel {
        if (reserved < 0 || reserved > onHand) {
            throw new IllegalArgumentException("need 0 <= reserved <= onHand: " + reserved + "/" + onHand);
        }
    }

    public int available() {
        return onHand - reserved;
    }
}
