package lld.m07.moneyminorunitsandbigdecimal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * An amount in the minor unit of one currency (cents for EUR, yen for JPY, fils for BHD). Immutable value type.
 *
 * <p>Invariants: the currency is a real one with a defined number of fraction digits (pseudo-currencies such as
 * XXX report -1 and are rejected); arithmetic only combines the same currency; arithmetic is exact or throws
 * {@link ArithmeticException}. There is no floating-point anywhere in this type's API.
 *
 * <p>Equality is the record's: same currency and same minor units. Scale cannot differ because there is none,
 * which is exactly the property BigDecimal's {@code equals} lacks.
 */
public record Money(Currency currency, long minorUnits) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(currency, "currency");
        if (currency.getDefaultFractionDigits() < 0) {
            throw new IllegalArgumentException("currency has no minor unit: " + currency.getCurrencyCode());
        }
    }

    public static Money ofMinor(String currencyCode, long minorUnits) {
        return new Money(Currency.getInstance(currencyCode), minorUnits);
    }

    /**
     * Converts a decimal amount in major units (for example 12.34 euros) to minor units.
     *
     * @throws ArithmeticException if the value needs rounding and {@code rounding} is {@link RoundingMode#UNNECESSARY},
     *                             or if it does not fit in a long
     */
    public static Money ofMajor(String currencyCode, BigDecimal major, RoundingMode rounding) {
        Currency currency = Currency.getInstance(currencyCode);
        Objects.requireNonNull(major, "major");
        Objects.requireNonNull(rounding, "rounding");
        BigDecimal minor = major.movePointRight(Math.max(currency.getDefaultFractionDigits(), 0))
                .setScale(0, rounding);
        return new Money(currency, minor.longValueExact());
    }

    /** Strict parse: more decimals than the currency allows is an error, never silent rounding. */
    public static Money parse(String currencyCode, String text) {
        return ofMajor(currencyCode, new BigDecimal(text), RoundingMode.UNNECESSARY);
    }

    public int fractionDigits() {
        return currency.getDefaultFractionDigits();
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(currency, Math.addExact(minorUnits, other.minorUnits));
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(currency, Math.subtractExact(minorUnits, other.minorUnits));
    }

    public Money negate() {
        return new Money(currency, Math.negateExact(minorUnits));
    }

    public Money times(long quantity) {
        return new Money(currency, Math.multiplyExact(minorUnits, quantity));
    }

    /** Scales by a decimal factor (a tax rate, a discount) and rounds to whole minor units with the stated mode. */
    public Money times(BigDecimal factor, RoundingMode rounding) {
        Objects.requireNonNull(factor, "factor");
        Objects.requireNonNull(rounding, "rounding");
        BigDecimal result = BigDecimal.valueOf(minorUnits).multiply(factor).setScale(0, rounding);
        return new Money(currency, result.longValueExact());
    }

    public boolean isZero() {
        return minorUnits == 0;
    }

    public int signum() {
        return Long.signum(minorUnits);
    }

    /** The amount in major units with exactly the currency's number of decimals, for display and interchange. */
    public BigDecimal toMajor() {
        return BigDecimal.valueOf(minorUnits, fractionDigits());
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return Long.compare(minorUnits, other.minorUnits);
    }

    private void requireSameCurrency(Money other) {
        Objects.requireNonNull(other, "other");
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException(
                    "currency mismatch: " + currency.getCurrencyCode() + " vs " + other.currency.getCurrencyCode());
        }
    }

    @Override
    public String toString() {
        return toMajor().toPlainString() + " " + currency.getCurrencyCode();
    }
}
