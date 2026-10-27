package lld.cases.parking;

import java.util.Optional;

/** Minimizes walking distance: the closest free spot of any size that fits. Stateless. */
public final class NearestSpotPolicy implements AllocationPolicy {
    @Override
    public Optional<Spot> choose(VehicleSize vehicle, FreeSpots free) {
        Optional<Spot> best = Optional.empty();
        for (VehicleSize size : VehicleSize.values()) {
            if (!vehicle.fitsIn(size)) {
                continue;
            }
            Optional<Spot> candidate = free.nearest(size);
            if (candidate.isPresent() && (best.isEmpty() || candidate.get().compareTo(best.get()) < 0)) {
                best = candidate;
            }
        }
        return best;
    }
}
