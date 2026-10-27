package lld.m05.adapterandfacadeatboundaries;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * One entry point for the common path across stock, payment and shipping. It owns the ordering and the
 * compensation rule, and it deliberately does not hide the subsystems from callers who need more.
 */
public final class CheckoutFacade {
    private final Stock stock;
    private final PaymentPort payments;
    private final Shipping shipping;

    public CheckoutFacade(Stock stock, PaymentPort payments, Shipping shipping) {
        this.stock = Objects.requireNonNull(stock, "stock");
        this.payments = Objects.requireNonNull(payments, "payments");
        this.shipping = Objects.requireNonNull(shipping, "shipping");
    }

    public CheckoutResult placeOrder(String orderId, String sku, int quantity, BigDecimal total) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        Charge charge = new Charge(orderId, total);
        if (!stock.reserve(sku, quantity)) {
            return new CheckoutResult.OutOfStock(sku);
        }
        Outcome outcome;
        try {
            outcome = payments.charge(charge);
        } catch (RuntimeException e) {
            stock.release(sku, quantity);
            throw e;
        }
        return switch (outcome) {
            case Outcome.Approved a -> new CheckoutResult.Placed(a.reference(), shipping.schedule(orderId, sku, quantity));
            case Outcome.Declined d -> {
                stock.release(sku, quantity);
                yield new CheckoutResult.PaymentDeclined(d.reason());
            }
            case Outcome.Unavailable u -> new CheckoutResult.PaymentUnknown(u.detail());
        };
    }
}
