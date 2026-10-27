package lld.m05.ocpandextensionpoints;

import java.math.BigDecimal;

/**
 * The extension point. Contract: return the discount in currency units for this cart; zero means
 * "does not apply". Implementations must be pure and must not return a negative amount; the
 * {@link PriceCalculator} enforces the non-negative and not-above-subtotal limits regardless.
 */
@FunctionalInterface
public interface DiscountRule {
    BigDecimal discountFor(Cart cart);
}
