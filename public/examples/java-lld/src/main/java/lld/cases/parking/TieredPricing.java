package lld.cases.parking;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;

/**
 * Grace period, then a first-hour price, then a per-started-hour price, capped per started day.
 * Each full 24 hours costs exactly the daily cap. Immutable and thread-safe.
 */
public final class TieredPricing implements PricingPolicy {
    /** Prices for one vehicle size. The daily cap must be at least the first-hour price. */
    public record Rate(Money firstHour, Money extraHour, Money dailyCap) {
        public Rate {
            if (firstHour == null || extraHour == null || dailyCap == null) {
                throw new NullPointerException("rate fields must not be null");
            }
            if (dailyCap.compareTo(firstHour) < 0) {
                throw new IllegalArgumentException("daily cap below first-hour price");
            }
        }
    }

    private final Duration grace;
    private final EnumMap<VehicleSize, Rate> rates;

    public TieredPricing(Duration grace, Map<VehicleSize, Rate> rates) {
        if (grace.isNegative()) {
            throw new IllegalArgumentException("grace cannot be negative");
        }
        this.grace = grace;
        this.rates = new EnumMap<>(VehicleSize.class);
        this.rates.putAll(rates);
        for (VehicleSize size : VehicleSize.values()) {
            if (!this.rates.containsKey(size)) {
                throw new IllegalArgumentException("missing rate for " + size);
            }
        }
    }

    @Override
    public Money fee(VehicleSize vehicle, Duration parked) {
        if (parked.isNegative()) {
            throw new IllegalArgumentException("parked duration cannot be negative: " + parked);
        }
        if (parked.compareTo(grace) <= 0) {
            return Money.ZERO;
        }
        Rate rate = rates.get(vehicle);
        long fullDays = parked.toDays();
        Money fee = rate.dailyCap().times(fullDays);
        Duration remainder = parked.minus(Duration.ofDays(fullDays));
        if (!remainder.isZero()) {
            long startedHours = remainder.toHours();
            if (!remainder.equals(Duration.ofHours(startedHours))) {
                startedHours++;
            }
            Money partialDay = rate.firstHour().plus(rate.extraHour().times(startedHours - 1));
            fee = fee.plus(partialDay.min(rate.dailyCap()));
        }
        return fee;
    }
}
