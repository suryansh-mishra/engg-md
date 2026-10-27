package lld.cases.vending;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Largest-coin-first heuristic. It is optimal only for "canonical" coin systems and, because the stock
 * is limited, it can also report "impossible" when a valid combination exists. It is kept as an
 * exhibit and as the test oracle for what greedy gets wrong; the machine uses {@link MinCoinChangeMaker}.
 * Stateless and thread-safe.
 */
public final class GreedyChangeMaker implements ChangeMaker {
    @Override
    public Optional<Coins> makeChange(long amount, Coins available) {
        if (amount < 0) {
            throw new IllegalArgumentException("amount cannot be negative: " + amount);
        }
        List<Map.Entry<Coin, Integer>> descending = new ArrayList<>(available.counts().entrySet());
        Collections.reverse(descending);
        TreeMap<Coin, Integer> chosen = new TreeMap<>();
        long remaining = amount;
        for (Map.Entry<Coin, Integer> entry : descending) {
            long take = Math.min(entry.getValue(), remaining / entry.getKey().cents());
            if (take > 0) {
                chosen.put(entry.getKey(), (int) take);
                remaining -= take * entry.getKey().cents();
            }
        }
        return remaining == 0 ? Optional.of(new Coins(chosen)) : Optional.empty();
    }
}
