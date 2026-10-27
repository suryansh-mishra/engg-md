package lld.m05.compositiondelegationandstrategy;

import java.util.Objects;

public record Vehicle(String plate, Size size) {
    public Vehicle {
        Objects.requireNonNull(plate, "plate");
        Objects.requireNonNull(size, "size");
        if (plate.isBlank()) {
            throw new IllegalArgumentException("plate must be non-blank");
        }
    }
}
