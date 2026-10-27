package lld.cases.parking;

import java.util.Optional;

/**
 * Chooses a spot for a vehicle. Implementations must be pure: no side effects, no blocking, no
 * retained references. The lot calls them while holding its lock.
 */
@FunctionalInterface
public interface AllocationPolicy {
    Optional<Spot> choose(VehicleSize vehicle, FreeSpots free);
}
