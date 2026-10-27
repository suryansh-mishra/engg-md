package lld.cases.parking;

import java.util.Optional;

/**
 * Preserves large spots: the smallest size that fits, nearest within that size. Stateless.
 * A small car never takes a large spot while a smaller one is free.
 */
public final class BestFitPolicy implements AllocationPolicy {
    @Override
    public Optional<Spot> choose(VehicleSize vehicle, FreeSpots free) {
        for (VehicleSize size : VehicleSize.values()) {
            if (!vehicle.fitsIn(size)) {
                continue;
            }
            Optional<Spot> candidate = free.nearest(size);
            if (candidate.isPresent()) {
                return candidate;
            }
        }
        return Optional.empty();
    }
}
