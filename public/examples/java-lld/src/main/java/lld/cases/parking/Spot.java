package lld.cases.parking;

import java.util.Comparator;

/**
 * A physical parking spot. The natural order is "distance from the entrance": lower level first,
 * then lower number. Immutable.
 */
public record Spot(int level, int number, VehicleSize size) implements Comparable<Spot> {
    private static final Comparator<Spot> BY_POSITION =
            Comparator.comparingInt(Spot::level).thenComparingInt(Spot::number);

    public Spot {
        if (level < 0 || number < 0) {
            throw new IllegalArgumentException("level and number must be non-negative");
        }
        if (size == null) {
            throw new NullPointerException("size");
        }
    }

    @Override
    public int compareTo(Spot other) {
        return BY_POSITION.compare(this, other);
    }

    @Override
    public String toString() {
        return "L" + level + "-" + number + "/" + size;
    }
}
