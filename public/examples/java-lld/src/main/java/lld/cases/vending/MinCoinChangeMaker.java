package lld.cases.vending;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Exact bounded change-making by dynamic programming: finds a sub-multiset of the available coins that
 * sums to the amount using the fewest coins, or proves none exists.
 *
 * <p>Cost: time O(D * A * C) and memory O(D * A) for D denominations, amount A cents and at most C
 * usable coins per denomination. The amount is therefore capped at {@link #MAX_AMOUNT}; the machine
 * caps accepted credit far below that. Ties between equally small answers are broken
 * deterministically but not by any documented preference. Stateless and thread-safe.
 */
public final class MinCoinChangeMaker implements ChangeMaker {
    public static final long MAX_AMOUNT = 1_000_000;
    private static final int UNREACHABLE = Integer.MAX_VALUE;

    @Override
    public Optional<Coins> makeChange(long amount, Coins available) {
        if (amount < 0 || amount > MAX_AMOUNT) {
            throw new IllegalArgumentException("amount out of range 0.." + MAX_AMOUNT + ": " + amount);
        }
        if (amount == 0) {
            return Optional.of(Coins.empty());
        }
        int target = (int) amount;
        List<Coin> usable = new ArrayList<>();
        for (Coin coin : available.counts().keySet()) {
            if (coin.cents() <= target) {
                usable.add(coin);
            }
        }
        int[][] chosenCount = new int[usable.size()][target + 1];
        int[] previous = new int[target + 1];
        Arrays.fill(previous, UNREACHABLE);
        previous[0] = 0;
        for (int i = 0; i < usable.size(); i++) {
            int value = usable.get(i).cents();
            int stock = available.count(usable.get(i));
            int[] current = new int[target + 1];
            for (int sum = 0; sum <= target; sum++) {
                int best = UNREACHABLE;
                for (int k = 0; k <= stock && (long) k * value <= sum; k++) {
                    int coinsBefore = previous[sum - k * value];
                    if (coinsBefore != UNREACHABLE && coinsBefore + k < best) {
                        best = coinsBefore + k;
                        chosenCount[i][sum] = k;
                    }
                }
                current[sum] = best;
            }
            previous = current;
        }
        if (previous[target] == UNREACHABLE) {
            return Optional.empty();
        }
        TreeMap<Coin, Integer> result = new TreeMap<>();
        int remaining = target;
        for (int i = usable.size() - 1; i >= 0; i--) {
            int k = chosenCount[i][remaining];
            if (k > 0) {
                result.put(usable.get(i), k);
                remaining -= k * usable.get(i).cents();
            }
        }
        return Optional.of(new Coins(result));
    }
}
