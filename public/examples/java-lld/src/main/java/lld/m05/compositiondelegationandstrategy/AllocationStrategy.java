package lld.m05.compositiondelegationandstrategy;

import java.util.List;
import java.util.Optional;

/**
 * Chooses which free spot a vehicle gets. Contract: the lot passes only free spots that already
 * fit the vehicle and never passes an empty list; the result must be one of the candidates.
 * Implementations may keep their own state but must not modify the list.
 */
public interface AllocationStrategy {
    Optional<Spot> choose(List<Spot> candidates, Vehicle vehicle);
}
