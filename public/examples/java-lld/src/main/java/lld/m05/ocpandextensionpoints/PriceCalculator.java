package lld.m05.ocpandextensionpoints;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Applies the single best rule. Policy (documented, tested): rules do not stack; the largest
 * discount wins; a discount is clamped to the range 0..subtotal so no extension can make the
 * price negative or turn a discount into a surcharge.
 *
 * <p>Thread safety: immutable if the supplied rules are pure, as the contract requires.
 */
public final class PriceCalculator {
    private final List<DiscountRule> rules;

    public PriceCalculator(List<DiscountRule> rules) {
        this.rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
    }

    public BigDecimal price(Cart cart) {
        BigDecimal subtotal = cart.subtotal();
        BigDecimal best = BigDecimal.ZERO;
        for (DiscountRule rule : rules) {
            BigDecimal offered = Objects.requireNonNull(rule.discountFor(cart), "a rule returned null");
            if (offered.compareTo(best) > 0) {
                best = offered;
            }
        }
        return subtotal.subtract(best.min(subtotal));
    }
}
