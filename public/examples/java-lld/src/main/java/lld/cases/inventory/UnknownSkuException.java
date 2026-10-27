package lld.cases.inventory;

public final class UnknownSkuException extends InventoryException {
    private final String sku;

    public UnknownSkuException(String sku) {
        super("unknown sku: " + sku);
        this.sku = sku;
    }

    public String sku() {
        return sku;
    }
}
