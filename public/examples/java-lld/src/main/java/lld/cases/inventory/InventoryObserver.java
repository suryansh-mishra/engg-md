package lld.cases.inventory;

/**
 * Test and diagnostics hook around per-SKU lock acquisition. {@code afterLock} runs while the SKU lock is held, so
 * implementations must be fast and must not call back into the service. Production code uses {@link #NONE}.
 */
public interface InventoryObserver {
    InventoryObserver NONE = new InventoryObserver() { };

    default void beforeLock(String sku) { }

    default void afterLock(String sku) { }
}
