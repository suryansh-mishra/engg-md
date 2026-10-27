package lld.m02.lambdasfunctionalinterfacesandstreams;

/**
 * A functional interface: exactly one abstract method, so a lambda or method reference can
 * stand in for an implementation. {@code @FunctionalInterface} makes the compiler enforce that.
 */
@FunctionalInterface
public interface Discount {

    /** @return the price in cents after applying the discount; must not be negative */
    long apply(long priceCents);

    /** A default method does not count against the single-abstract-method rule. */
    default Discount then(Discount next) {
        return price -> next.apply(apply(price));
    }

    static Discount percentOff(int percent) {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("percent must be in [0, 100]: " + percent);
        }
        return price -> price - price * percent / 100;
    }

    static Discount none() {
        return price -> price;
    }
}
