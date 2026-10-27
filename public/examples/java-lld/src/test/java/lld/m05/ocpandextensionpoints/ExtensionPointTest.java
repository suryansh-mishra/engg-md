package lld.m05.ocpandextensionpoints;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import lld.m05.ocpandextensionpoints.Cart.Item;
import lld.m05.ocpandextensionpoints.demo.EnumSwitchPricing;
import lld.m05.ocpandextensionpoints.demo.EnumSwitchPricing.Promotion;
import org.junit.jupiter.api.Test;

class ExtensionPointTest {

    private static final Cart CART = new Cart(List.of(
            new Item("tea", 4, new BigDecimal("2.50")),
            new Item("mug", 1, new BigDecimal("8.00"))));

    @Test
    void bestSingleRuleWins() {
        PriceCalculator calculator = new PriceCalculator(List.of(
                Rules.percentOff(new BigDecimal("10")),
                Rules.everyNthFree("tea", 2)));

        assertEquals(0, new BigDecimal("13.00").compareTo(calculator.price(CART)));
    }

    @Test
    void newRuleNeedsNoChangeToTheCalculator() {
        DiscountRule mugsFree = cart -> cart.items().stream()
                .filter(item -> item.sku().equals("mug"))
                .map(Item::total)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        PriceCalculator calculator = new PriceCalculator(List.of(Rules.percentOff(new BigDecimal("10")), mugsFree));

        assertEquals(0, new BigDecimal("10.00").compareTo(calculator.price(CART)));
    }

    @Test
    void anExtensionCannotMakeThePriceNegativeOrASurcharge() {
        DiscountRule greedy = cart -> new BigDecimal("1000");
        DiscountRule surcharge = cart -> new BigDecimal("-5");

        assertEquals(0, BigDecimal.ZERO.compareTo(new PriceCalculator(List.of(greedy)).price(CART)));
        assertEquals(0, CART.subtotal().compareTo(new PriceCalculator(List.of(surcharge)).price(CART)));
    }

    @Test
    void aRuleReturningNullFailsLoudly() {
        PriceCalculator calculator = new PriceCalculator(List.of(cart -> null));
        assertThrows(NullPointerException.class, () -> calculator.price(CART));
    }

    @Test
    void ruleFactoriesRejectNonsense() {
        assertThrows(IllegalArgumentException.class, () -> Rules.percentOff(new BigDecimal("101")));
        assertThrows(IllegalArgumentException.class, () -> Rules.everyNthFree("tea", 1));
    }

    @Test
    void closedSwitchSilentlyIgnoresAPromotionNobodyImplemented() {
        BigDecimal subtotal = CART.subtotal();

        assertEquals(0, subtotal.compareTo(EnumSwitchPricing.price(CART, Promotion.HAPPY_HOUR)));
        assertEquals(0, new BigDecimal("16.2000").compareTo(EnumSwitchPricing.price(CART, Promotion.TEN_PERCENT)));
    }

    @Test
    void sealedShippingSwitchCoversEveryPermittedType() {
        assertEquals(499, ShippingMethod.feeCents(new ShippingMethod.Standard()));
        assertEquals(1299, ShippingMethod.feeCents(new ShippingMethod.Express()));
        assertEquals(0, ShippingMethod.feeCents(new ShippingMethod.Pickup()));
    }
}
