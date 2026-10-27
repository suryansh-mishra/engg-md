package lld.cases.vending;

/** A coin denomination in cents. Immutable and ordered by value. */
public record Coin(int cents) implements Comparable<Coin> {
    public Coin {
        if (cents <= 0) {
            throw new IllegalArgumentException("coin value must be positive: " + cents);
        }
    }

    @Override
    public int compareTo(Coin other) {
        return Integer.compare(cents, other.cents);
    }

    @Override
    public String toString() {
        return cents + "c";
    }
}
