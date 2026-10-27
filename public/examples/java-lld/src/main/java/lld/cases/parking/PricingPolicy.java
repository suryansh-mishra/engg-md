package lld.cases.parking;

import java.time.Duration;

/**
 * Computes the fee for a completed stay. Contract: the result is never negative and never decreases
 * as {@code parked} grows. Implementations must be pure and thread-safe.
 */
@FunctionalInterface
public interface PricingPolicy {
    Money fee(VehicleSize vehicle, Duration parked);
}
