package lld.m04.sequencestateandpackagediagrams;

import java.util.Objects;

/**
 * The flow drawn in the lesson's sequence diagram: reserve stock, charge, and if the charge is
 * declined release the stock (the diagram's {@code alt} fragment).
 *
 * <p>Thread safety: stateless apart from its collaborators.
 */
public final class OrderFlow {

    public interface Inventory {
        /** @return true when stock was reserved */
        boolean reserve(String sku, int quantity);

        void release(String sku, int quantity);
    }

    public interface Payments {
        /** @return true when the charge was accepted */
        boolean charge(String customer, long cents);
    }

    public enum Outcome { PLACED, OUT_OF_STOCK, PAYMENT_DECLINED }

    private final Inventory inventory;
    private final Payments payments;

    public OrderFlow(Inventory inventory, Payments payments) {
        this.inventory = Objects.requireNonNull(inventory, "inventory");
        this.payments = Objects.requireNonNull(payments, "payments");
    }

    public Outcome place(String customer, String sku, int quantity, long cents) {
        if (!inventory.reserve(sku, quantity)) {
            return Outcome.OUT_OF_STOCK;
        }
        if (!payments.charge(customer, cents)) {
            inventory.release(sku, quantity);
            return Outcome.PAYMENT_DECLINED;
        }
        return Outcome.PLACED;
    }
}
