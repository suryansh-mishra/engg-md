package lld.m05.compositiondelegationandstrategy;

import java.util.Objects;

/** A parking spot. {@code distance} is steps from the entrance; smaller is closer. */
public record Spot(int id, int distance, Size size) {
    public Spot {
        Objects.requireNonNull(size, "size");
        if (distance < 0) {
            throw new IllegalArgumentException("distance must not be negative");
        }
    }

    public boolean fits(Vehicle vehicle) {
        return size.compareTo(vehicle.size()) >= 0;
    }
}
