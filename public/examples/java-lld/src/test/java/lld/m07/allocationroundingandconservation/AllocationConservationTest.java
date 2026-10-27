package lld.m07.allocationroundingandconservation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;
import lld.m07.moneyminorunitsandbigdecimal.Money;
import org.junit.jupiter.api.Test;

class AllocationConservationTest {

    private static List<Long> minor(List<Money> shares) {
        return shares.stream().map(Money::minorUnits).toList();
    }

    private static Money eur(long minor) {
        return Money.ofMinor("EUR", minor);
    }

    @Test
    void remainderGoesToLowestIndexesWhenWeightsAreEqual() {
        assertEquals(List.of(34L, 33L, 33L), minor(Allocator.allocate(eur(100), 1, 1, 1)));
        assertEquals(List.of(1L, 1L, 0L), minor(Allocator.allocate(eur(2), 1, 1, 1)));
        assertEquals(List.of(1L, 0L, 0L), minor(Allocator.allocate(eur(1), 1, 1, 1)));
        assertEquals(List.of(34L, 33L, 33L), minor(Allocator.allocateEqually(Money.ofMinor("JPY", 100), 3)));
    }

    @Test
    void largestFractionalRemainderBeatsLowestIndex() {
        assertEquals(List.of(38L, 37L, 25L), minor(Allocator.allocate(eur(100), 3, 3, 2)), "tie on 4/8: index 0 wins");
        assertEquals(List.of(2L, 3L), minor(Allocator.allocate(eur(5), 1, 2)), "5/3: 1.67 and 3.33");
        assertEquals(List.of(0L, 3L, 2L), minor(Allocator.allocate(eur(5), 0, 1, 1)), "zero weight never receives");
        assertEquals(List.of(2L, 1L, 2L), minor(Allocator.allocate(eur(5), 2, 1, 2)));
    }

    @Test
    void negativeTotalsMirrorPositiveOnes() {
        assertEquals(List.of(-34L, -33L, -33L), minor(Allocator.allocate(eur(-100), 1, 1, 1)));
        assertEquals(List.of(0L, 0L), minor(Allocator.allocate(eur(0), 5, 7)));
    }

    @Test
    void extremeTotalsAndWeightsDoNotOverflowInternally() {
        assertEquals(List.of(Long.MIN_VALUE), minor(Allocator.allocate(eur(Long.MIN_VALUE), 1)));
        assertEquals(List.of(Long.MIN_VALUE / 2, Long.MIN_VALUE / 2), minor(Allocator.allocate(eur(Long.MIN_VALUE), 1, 1)));
        List<Money> big = Allocator.allocate(eur(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE);
        assertEquals(List.of(4611686018427387904L, 4611686018427387903L), minor(big));
        List<Money> three = Allocator.allocate(eur(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);
        long sum = 0;
        for (Money m : three) {
            sum = Math.addExact(sum, m.minorUnits());
        }
        assertEquals(Long.MAX_VALUE, sum);
    }

    @Test
    void invalidInputsAreRejectedBeforeAnyWork() {
        assertThrows(IllegalArgumentException.class, () -> Allocator.allocate(eur(10)));
        assertThrows(IllegalArgumentException.class, () -> Allocator.allocate(eur(10), 0, 0));
        assertThrows(IllegalArgumentException.class, () -> Allocator.allocate(eur(10), 1, -1));
        assertThrows(IllegalArgumentException.class, () -> Allocator.allocateEqually(eur(10), 0));
        assertThrows(NullPointerException.class, () -> Allocator.allocate(null, 1));
    }

    @Test
    void everyShareKeepsTheTotalsCurrencyAndMinorUnitScale() {
        List<Money> shares = Allocator.allocate(Money.ofMinor("BHD", 1000), 1, 1, 1);
        assertTrue(shares.stream().allMatch(m -> m.currency().getCurrencyCode().equals("BHD")));
        assertEquals("0.334 BHD", shares.get(0).toString());
        assertThrows(UnsupportedOperationException.class, () -> shares.add(eur(1)), "result list is immutable");
    }

    @Test
    void seededRandomizedConservationAndFairnessProperties() {
        long seed = Long.getLong("lld.seed", 20250601L);
        System.out.println("AllocationConservationTest seed=" + seed + " (override with -Dlld.seed=...)");
        RandomGenerator random = RandomGeneratorFactory.of("L64X128MixRandom").create(seed);
        for (int round = 0; round < 5_000; round++) {
            long total = switch (random.nextInt(4)) {
                case 0 -> random.nextLong(-1_000L, 1_000L);
                case 1 -> random.nextLong(-1_000_000_000_000L, 1_000_000_000_000L);
                case 2 -> random.nextBoolean() ? Long.MAX_VALUE - random.nextLong(5) : Long.MIN_VALUE + random.nextLong(5);
                default -> random.nextLong();
            };
            int n = 1 + random.nextInt(12);
            long[] weights = new long[n];
            for (int i = 0; i < n; i++) {
                weights[i] = random.nextInt(3) == 0 ? 0 : random.nextLong(1, random.nextBoolean() ? 100 : Long.MAX_VALUE / 16);
            }
            if (Arrays.stream(weights).sum() == 0) {
                weights[random.nextInt(n)] = 1;
            }
            String context = "seed=" + seed + " round=" + round + " total=" + total + " weights=" + Arrays.toString(weights);

            List<Money> shares = Allocator.allocate(eur(total), weights);
            assertEquals(shares, Allocator.allocate(eur(total), weights), context + " not deterministic");

            BigInteger sumOfShares = BigInteger.ZERO;
            BigInteger weightSum = Arrays.stream(weights).mapToObj(BigInteger::valueOf).reduce(BigInteger.ZERO, BigInteger::add);
            for (int i = 0; i < n; i++) {
                long share = shares.get(i).minorUnits();
                sumOfShares = sumOfShares.add(BigInteger.valueOf(share));
                BigInteger exactTimesSum = BigInteger.valueOf(total).multiply(BigInteger.valueOf(weights[i]));
                BigInteger error = BigInteger.valueOf(share).multiply(weightSum).subtract(exactTimesSum).abs();
                assertTrue(error.compareTo(weightSum) < 0, context + " share " + i + " is not within one minor unit");
                if (weights[i] == 0) {
                    assertEquals(0, share, context + " zero weight got money");
                }
                assertTrue(total >= 0 ? share >= 0 : share <= 0, context + " sign flipped");
            }
            assertEquals(BigInteger.valueOf(total), sumOfShares, context + " conservation violated");

            if (total != Long.MIN_VALUE) {
                List<Money> mirror = Allocator.allocate(eur(-total), weights);
                for (int i = 0; i < n; i++) {
                    assertEquals(-mirror.get(i).minorUnits(), shares.get(i).minorUnits(), context + " mirror broken");
                }
            }
        }
    }
}
