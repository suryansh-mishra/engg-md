package lld.cases.parking;

import java.util.Optional;

/**
 * Read-only view of the free spots, handed to an {@link AllocationPolicy} for the duration of one
 * call. It must not be retained: the lot mutates the underlying sets afterwards.
 */
public interface FreeSpots {
    /** The free spot of exactly this size that is closest to the entrance, if any. */
    Optional<Spot> nearest(VehicleSize spotSize);
}
