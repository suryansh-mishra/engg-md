package lld.m05.ocpandextensionpoints;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/** Built-in rules. Each is a small pure function; adding another rule never edits the calculator. */
public final class Rules {
    private Rules() {
    }

    public static DiscountRule percentOff(BigDecimal percent) {
        Objects.requireNonNull(percent, "percent");
        if (percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("percent must be within 0..100");
        }
        return cart -> cart.subtotal().multiply(percent).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
    }

    public static DiscountRule flatOff(BigDecimal amount, BigDecimal minimumSubtotal) {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(minimumSubtotal, "minimumSubtotal");
        return cart -> cart.subtotal().compareTo(minimumSubtotal) >= 0 ? amount : BigDecimal.ZERO;
    }

    /** For each full group of {@code groupSize} units of one sku, one unit is free. */
    public static DiscountRule everyNthFree(String sku, int groupSize) {
        Objects.requireNonNull(sku, "sku");
        if (groupSize < 2) {
            throw new IllegalArgumentException("groupSize must be at least 2");
        }
        return cart -> cart.items().stream()
                .filter(item -> item.sku().equals(sku))
                .map(item -> item.unitPrice().multiply(BigDecimal.valueOf(item.quantity() / groupSize)))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
