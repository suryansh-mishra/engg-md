package lld.m10.propertybasedtestsforinvariants;

import java.util.Objects;

/**
 * An amount in minor units (cents for USD) with a currency code; arithmetic is exact.
 *
 * <p>This is a local, self-contained type for the property examples; it is not the money model
 * of the money lessons. Text form is {@code "-12.34 USD"}: a sign, major units, a dot, exactly
 * two minor digits, a space and the currency.
 *
 * <p>Thread safety: immutable.
 */
public record Money(long minorUnits, String currency) {
    public Money {
        Objects.requireNonNull(currency, "currency");
        if (currency.length() != 3) {
            throw new IllegalArgumentException("currency must be a 3-letter code");
        }
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.addExact(minorUnits, other.minorUnits), currency);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("currency mismatch: " + currency + " vs " + other.currency);
        }
    }

    public String format() {
        long abs = Math.abs(minorUnits);
        return (minorUnits < 0 ? "-" : "") + (abs / 100) + "." + String.format("%02d", abs % 100) + " " + currency;
    }

    public static Money parse(String text) {
        int space = text.lastIndexOf(' ');
        int dot = text.indexOf('.');
        if (space < 0 || dot < 0 || dot > space) {
            throw new IllegalArgumentException("not a money string: " + text);
        }
        boolean negative = text.startsWith("-");
        long major = Long.parseLong(text.substring(negative ? 1 : 0, dot));
        long minor = Long.parseLong(text.substring(dot + 1, space));
        if (text.substring(dot + 1, space).length() != 2) {
            throw new IllegalArgumentException("expected two minor digits: " + text);
        }
        long total = Math.addExact(Math.multiplyExact(major, 100L), minor);
        return new Money(negative ? -total : total, text.substring(space + 1));
    }
}
