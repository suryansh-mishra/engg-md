package lld.cases.parking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Random;
import lld.cases.parking.TieredPricing.Rate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TieredPricingTest {
    private static final Rate RATE = new Rate(new Money(500), new Money(300), new Money(2000));

    private static TieredPricing pricing() {
        Map<VehicleSize, Rate> rates = new EnumMap<>(VehicleSize.class);
        for (VehicleSize size : VehicleSize.values()) {
            rates.put(size, RATE);
        }
        return new TieredPricing(Duration.ofMinutes(15), rates);
    }

    @ParameterizedTest(name = "{0} seconds costs {1} cents")
    @CsvSource({
        "0, 0",
        "900, 0",
        "901, 500",
        "3600, 500",
        "3601, 800",
        "7200, 800",
        "7201, 1100",
        "21600, 2000",
        "86399, 2000",
        "86400, 2000",
        "86401, 2500",
        "90000, 2500",
        "90001, 2800",
        "172800, 4000",
    })
    void feeFollowsTheTierTable(long seconds, long expectedCents) {
        assertEquals(new Money(expectedCents), pricing().fee(VehicleSize.MEDIUM, Duration.ofSeconds(seconds)));
    }

    @Test
    void feeIsNeverNegativeAndNeverDecreasesWithDuration() {
        long seed = 20261025L;
        Random random = new Random(seed);
        TieredPricing pricing = pricing();
        for (int i = 0; i < 5_000; i++) {
            long a = random.nextInt(4 * 86_400);
            long b = a + random.nextInt(2 * 86_400);
            Money feeA = pricing.fee(VehicleSize.SMALL, Duration.ofSeconds(a));
            Money feeB = pricing.fee(VehicleSize.SMALL, Duration.ofSeconds(b));
            assertTrue(feeA.cents() >= 0, "seed " + seed);
            assertTrue(feeA.compareTo(feeB) <= 0, "seed " + seed + " a=" + a + " b=" + b);
        }
    }

    @Test
    void negativeDurationIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> pricing().fee(VehicleSize.SMALL, Duration.ofSeconds(-1)));
    }

    @Test
    void ratesMustCoverEverySizeAndCapMustCoverFirstHour() {
        assertThrows(IllegalArgumentException.class,
                () -> new TieredPricing(Duration.ZERO, Map.of(VehicleSize.SMALL, RATE)));
        assertThrows(IllegalArgumentException.class, () -> new Rate(new Money(500), new Money(1), new Money(499)));
    }
}
