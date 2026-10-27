package lld.cases.parking;

/** Non-negative amount in minor currency units (cents). Immutable; arithmetic is overflow-checked. */
public record Money(long cents) implements Comparable<Money> {
    public static final Money ZERO = new Money(0);

    public Money {
        if (cents < 0) {
            throw new IllegalArgumentException("money cannot be negative: " + cents);
        }
    }

    public Money plus(Money other) {
        return new Money(Math.addExact(cents, other.cents));
    }

    public Money times(long factor) {
        if (factor < 0) {
            throw new IllegalArgumentException("factor cannot be negative: " + factor);
        }
        return new Money(Math.multiplyExact(cents, factor));
    }

    public Money min(Money other) {
        return compareTo(other) <= 0 ? this : other;
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(cents, other.cents);
    }

    @Override
    public String toString() {
        return String.format("%d.%02d", cents / 100, cents % 100);
    }
}
