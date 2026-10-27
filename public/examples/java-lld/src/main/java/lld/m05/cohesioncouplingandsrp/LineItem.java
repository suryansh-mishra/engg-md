package lld.m05.cohesioncouplingandsrp;

import java.math.BigDecimal;
import java.util.Objects;

/** One invoice line. Immutable; safe to share between threads. */
public record LineItem(String sku, int quantity, BigDecimal unitPrice) {
    public LineItem {
        Objects.requireNonNull(sku, "sku");
        Objects.requireNonNull(unitPrice, "unitPrice");
        if (sku.isBlank() || quantity <= 0 || unitPrice.signum() < 0) {
            throw new IllegalArgumentException("sku must be non-blank, quantity positive, price not negative");
        }
    }

    public BigDecimal total() {
        return unitPrice.multiply(BigDecimal.valueOf(quantity));
    }
}
