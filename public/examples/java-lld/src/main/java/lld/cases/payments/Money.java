package lld.cases.payments;

import java.util.Currency;
import java.util.Objects;

/** Non-negative amount in minor units (for example cents) of one currency. Never a floating-point type. */
public record Money(Currency currency, long minor) implements Comparable<Money> {
    public Money {
        Objects.requireNonNull(currency, "currency");
        if (minor < 0) {
            throw new IllegalArgumentException("amount must not be negative: " + minor);
        }
    }

    public static Money of(String currencyCode, long minor) {
        return new Money(Currency.getInstance(currencyCode), minor);
    }

    public static Money zero(Currency currency) {
        return new Money(currency, 0);
    }

    public boolean isPositive() {
        return minor > 0;
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(currency, Math.addExact(minor, other.minor));
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(currency, Math.subtractExact(minor, other.minor));
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return Long.compare(minor, other.minor);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("currency mismatch: " + currency + " vs " + other.currency);
        }
    }
}
