package lld.m05.ocpandextensionpoints.demo;

import java.math.BigDecimal;
import lld.m05.ocpandextensionpoints.Cart;

/**
 * Deliberately closed design: every new promotion means editing this switch. The {@code default}
 * branch turns a forgotten case into a silent full price.
 */
public final class EnumSwitchPricing {
    public enum Promotion { NONE, TEN_PERCENT, HAPPY_HOUR }

    private EnumSwitchPricing() {
    }

    public static BigDecimal price(Cart cart, Promotion promotion) {
        BigDecimal subtotal = cart.subtotal();
        switch (promotion) {
            case TEN_PERCENT:
                return subtotal.multiply(new BigDecimal("0.90"));
            default:
                return subtotal;
        }
    }
}
