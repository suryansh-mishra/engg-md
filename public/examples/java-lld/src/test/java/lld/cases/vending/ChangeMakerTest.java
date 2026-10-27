package lld.cases.vending;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class ChangeMakerTest {
    private final ChangeMaker greedy = new GreedyChangeMaker();
    private final ChangeMaker minimal = new MinCoinChangeMaker();

    private static Coins coins(Object... pairs) {
        TreeMap<Coin, Integer> map = new TreeMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(new Coin((Integer) pairs[i]), (Integer) pairs[i + 1]);
        }
        return new Coins(map);
    }

    @Test
    void greedyIsNotOptimalForANonCanonicalCoinSystem() {
        Coins plenty = coins(25, 10, 10, 10, 1, 10);
        Coins greedyAnswer = greedy.makeChange(40, plenty).orElseThrow();
        Coins minimalAnswer = minimal.makeChange(40, plenty).orElseThrow();
        assertEquals(7, greedyAnswer.size());
        assertEquals(4, minimalAnswer.size());
        assertEquals(coins(10, 4), minimalAnswer);
    }

    @Test
    void limitedStockMakesGreedyReportImpossibleWhenChangeExists() {
        Coins stock = coins(25, 1, 10, 3);
        assertTrue(greedy.makeChange(30, stock).isEmpty());
        assertEquals(coins(10, 3), minimal.makeChange(30, stock).orElseThrow());
    }

    @Test
    void genuinelyImpossibleAmountsAreReportedByBoth() {
        assertTrue(minimal.makeChange(5, coins(10, 1)).isEmpty());
        assertTrue(minimal.makeChange(15, coins(10, 2)).isEmpty());
        assertTrue(greedy.makeChange(15, coins(10, 2)).isEmpty());
    }

    @Test
    void zeroAmountNeedsNoCoinsAndOutOfRangeAmountsAreRejected() {
        assertEquals(Coins.empty(), minimal.makeChange(0, Coins.empty()).orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> minimal.makeChange(-1, Coins.empty()));
        assertThrows(IllegalArgumentException.class, () -> minimal.makeChange(MinCoinChangeMaker.MAX_AMOUNT + 1, Coins.empty()));
    }

    /** Exhaustive reference: minimum coin count over all sub-multisets, or empty when none sums to the amount. */
    private static Optional<Integer> bruteForceMinimum(List<Coin> denominations, int[] stock, int index, long remaining) {
        if (remaining == 0) {
            return Optional.of(0);
        }
        if (index == denominations.size()) {
            return Optional.empty();
        }
        Optional<Integer> best = Optional.empty();
        for (int k = 0; k <= stock[index] && (long) k * denominations.get(index).cents() <= remaining; k++) {
            Optional<Integer> rest = bruteForceMinimum(denominations, stock, index + 1, remaining - (long) k * denominations.get(index).cents());
            if (rest.isPresent() && (best.isEmpty() || rest.get() + k < best.get())) {
                best = Optional.of(rest.get() + k);
            }
        }
        return best;
    }

    @Test
    void minimalMatchesExhaustiveSearchAndNeverExceedsStockOnRandomInstances() {
        long seed = 6101L;
        Random random = new Random(seed);
        List<Coin> denominations = new ArrayList<>(List.of(new Coin(1), new Coin(3), new Coin(5), new Coin(10), new Coin(25)));
        for (int iteration = 0; iteration < 400; iteration++) {
            int[] stock = new int[denominations.size()];
            Map<Coin, Integer> counts = new TreeMap<>();
            for (int i = 0; i < stock.length; i++) {
                stock[i] = random.nextInt(5);
                counts.put(denominations.get(i), stock[i]);
            }
            Coins available = new Coins(counts);
            long amount = random.nextInt(100);
            Optional<Integer> expected = bruteForceMinimum(denominations, stock, 0, amount);
            Optional<Coins> actual = minimal.makeChange(amount, available);
            String context = "seed " + seed + " iteration " + iteration + " amount " + amount + " stock " + available;
            assertEquals(expected.isPresent(), actual.isPresent(), context);
            if (actual.isPresent()) {
                assertEquals(amount, actual.get().value(), context);
                assertEquals(expected.get().intValue(), actual.get().size(), context);
                assertEquals(available.value() - amount, available.minus(actual.get()).value(), context);
            }
            Optional<Coins> heuristic = greedy.makeChange(amount, available);
            if (heuristic.isPresent()) {
                assertTrue(actual.isPresent(), context);
                assertTrue(heuristic.get().size() >= actual.get().size(), context);
                assertEquals(amount, heuristic.get().value(), context);
            }
        }
    }
}
